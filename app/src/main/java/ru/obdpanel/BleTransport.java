package ru.obdpanel;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Адаптер ELM327 с Bluetooth Low Energy (BLE 4.0+): данные идут через GATT-характеристики. */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")
public class BleTransport extends Transport {
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context ctx;
    private final BluetoothDevice device;
    private final LinkedBlockingQueue<Integer> rx = new LinkedBlockingQueue<>();
    private final CountDownLatch ready = new CountDownLatch(1);
    private final Semaphore writeDone = new Semaphore(0);
    private volatile BluetoothGatt gatt;
    private volatile BluetoothGattCharacteristic writeChar;
    private volatile boolean failed;
    private volatile boolean lost;

    public BleTransport(Context ctx, BluetoothDevice device) {
        this.ctx = ctx.getApplicationContext();
        this.device = device;
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.discoverServices();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                lost = true;
                failed = true;
                ready.countDown();
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            BluetoothGattCharacteristic notify = null, write = null;
            for (BluetoothGattService s : g.getServices()) {
                String id = s.getUuid().toString().toLowerCase();
                // служебные сервисы (Generic Access / Attribute, Device Information) пропускаем
                if (id.startsWith("00001800") || id.startsWith("00001801") || id.startsWith("0000180a")) continue;
                BluetoothGattCharacteristic n = null, w = null;
                for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                    int p = c.getProperties();
                    if (n == null && (p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                            | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) n = c;
                    if (w == null && (p & (BluetoothGattCharacteristic.PROPERTY_WRITE
                            | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) w = c;
                }
                if (n != null && w != null) {
                    notify = n;
                    write = w;
                    break;
                }
            }
            if (notify == null) {
                failed = true;
                ready.countDown();
                return;
            }
            if ((write.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                write.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            } else {
                write.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            }
            writeChar = write;
            g.setCharacteristicNotification(notify, true);
            BluetoothGattDescriptor d = notify.getDescriptor(CCCD);
            if (d == null) {
                ready.countDown();
                return;
            }
            boolean indicate = (notify.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0;
            d.setValue(indicate ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            if (!g.writeDescriptor(d)) ready.countDown();
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            ready.countDown();
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue();
            if (v == null) return;
            for (byte b : v) rx.add(b & 0xFF);
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            writeDone.release();
        }
    };

    @Override
    public void open() throws Exception {
        gatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) throw new IOException("BLE недоступен");
        boolean ok = ready.await(15, TimeUnit.SECONDS);
        if (!ok || failed || writeChar == null) {
            close();
            throw new IOException("BLE-адаптер не отвечает");
        }
        Thread.sleep(300); // даём адаптеру включить уведомления
    }

    @Override
    public void write(byte[] data) throws IOException {
        BluetoothGatt g = gatt;
        BluetoothGattCharacteristic w = writeChar;
        if (g == null || w == null || lost) throw new IOException("соединение потеряно");
        for (int off = 0; off < data.length; off += 20) {
            byte[] chunk = Arrays.copyOfRange(data, off, Math.min(data.length, off + 20));
            writeDone.drainPermits();
            w.setValue(chunk);
            if (!g.writeCharacteristic(w)) throw new IOException("не удалось отправить команду");
            try {
                writeDone.tryAcquire(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }

    @Override
    public int read(long timeoutMs) throws IOException {
        try {
            Integer v = rx.poll(timeoutMs, TimeUnit.MILLISECONDS);
            if (v == null) {
                if (lost) throw new IOException("соединение потеряно");
                return -1;
            }
            return v;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    @Override
    public void close() {
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try {
                g.disconnect();
                g.close();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public String name() {
        String n = null;
        try {
            n = device.getName();
        } catch (Exception ignored) {
        }
        return "Bluetooth LE " + (n != null ? n : device.getAddress());
    }
}
