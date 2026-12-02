package ru.obdpanel;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** USB-порт адаптера OpenPort 2.0 (класс CDC-ACM) через штатный USB-хост Android, без сторонних библиотек. */
public class UsbCdcPort implements OpenPort2.Port {
    private static final String ACTION_PERMISSION = "ru.obdpanel.USB_PERMISSION";
    private static long lastRequest;

    private final UsbDeviceConnection conn;
    private final List<UsbInterface> claimed;
    private final UsbEndpoint in, out;

    private UsbCdcPort(UsbDeviceConnection conn, List<UsbInterface> claimed, UsbEndpoint in, UsbEndpoint out) {
        this.conn = conn;
        this.claimed = claimed;
        this.in = in;
        this.out = out;
    }

    public static UsbDevice find(Context ctx) {
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) return null;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (OpenPort2.matches(d.getVendorId(), d.getProductId())) return d;
        }
        return null;
    }

    /** Находит адаптер, при необходимости просит у водителя доступ к нему и открывает порт. */
    public static UsbCdcPort open(Context ctx) throws IOException {
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        UsbDevice dev = find(ctx);
        if (um == null || dev == null) {
            throw new IOException("OpenPort 2.0 не найден — подключите адаптер к USB магнитолы");
        }
        if (!um.hasPermission(dev)) {
            long now = System.currentTimeMillis();
            if (now - lastRequest > 20000) {
                lastRequest = now;
                Intent i = new Intent(ACTION_PERMISSION).setPackage(ctx.getPackageName());
                int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
                um.requestPermission(dev, PendingIntent.getBroadcast(ctx, 0, i, flags));
            }
            throw new IOException("разрешите доступ к USB-адаптеру в появившемся окне");
        }
        UsbDeviceConnection conn = um.openDevice(dev);
        if (conn == null) throw new IOException("не удалось открыть USB-адаптер");

        UsbEndpoint in = null, out = null;
        UsbInterface control = null;
        List<UsbInterface> claimed = new ArrayList<>();
        // сначала интерфейс данных CDC (класс 0x0A), потом любой другой с парой bulk-точек
        for (int pass = 0; pass < 2 && (in == null || out == null); pass++) {
            for (int n = 0; n < dev.getInterfaceCount(); n++) {
                UsbInterface f = dev.getInterface(n);
                if (f.getInterfaceClass() == UsbConstants.USB_CLASS_COMM && control == null) control = f;
                if (pass == 0 && f.getInterfaceClass() != UsbConstants.USB_CLASS_CDC_DATA) continue;
                UsbEndpoint i = null, o = null;
                for (int e = 0; e < f.getEndpointCount(); e++) {
                    UsbEndpoint ep = f.getEndpoint(e);
                    if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) {
                        if (i == null) i = ep;
                    } else if (o == null) {
                        o = ep;
                    }
                }
                if (i != null && o != null) {
                    if (!conn.claimInterface(f, true)) continue;
                    claimed.add(f);
                    in = i;
                    out = o;
                    break;
                }
            }
        }
        if (in == null || out == null) {
            conn.close();
            throw new IOException("у USB-адаптера нет последовательного порта");
        }
        if (control != null && !claimed.contains(control) && conn.claimInterface(control, true)) claimed.add(control);
        int ctrlId = control != null ? control.getId() : claimed.get(0).getId();

        // SET_LINE_CODING: 115200 бод, 1 стоп-бит, без чётности, 8 бит данных
        int baud = 115200;
        byte[] coding = {(byte) baud, (byte) (baud >> 8), (byte) (baud >> 16), (byte) (baud >> 24), 0, 0, 8};
        conn.controlTransfer(0x21, 0x20, 0, ctrlId, coding, coding.length, 1000);
        // SET_CONTROL_LINE_STATE: DTR и RTS подняты — без DTR адаптер молчит
        conn.controlTransfer(0x21, 0x22, 0x03, ctrlId, null, 0, 1000);
        return new UsbCdcPort(conn, claimed, in, out);
    }

    @Override
    public void write(byte[] data) throws IOException {
        int off = 0;
        while (off < data.length) {
            int n = conn.bulkTransfer(out, data, off, data.length - off, 1000);
            if (n <= 0) throw new IOException("USB-адаптер отключён");
            off += n;
        }
    }

    @Override
    public int read(byte[] buf, int timeoutMs) {
        int n = conn.bulkTransfer(in, buf, buf.length, Math.max(1, timeoutMs));
        return Math.max(0, n);
    }

    @Override
    public void close() {
        try {
            for (UsbInterface f : claimed) conn.releaseInterface(f);
            conn.close();
        } catch (Exception ignored) {
        }
    }
}
