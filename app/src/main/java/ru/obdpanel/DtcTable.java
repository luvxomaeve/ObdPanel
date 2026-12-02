package ru.obdpanel;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Таблицы кодов неисправностей Subaru из assets (адрес и бит каждого кода в памяти ЭБУ).
 * Файлы взяты из проекта Subaru SSM Dashboard (GPL-3.0), исходные определения — FreeSSM и RomRaider.
 */
public class DtcTable implements SsmLink.DtcSource {
    private final Context ctx;

    public DtcTable(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    @Override
    public List<SsmLink.DtcDef> load(boolean twoDigit) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (InputStream is = ctx.getAssets().open(twoDigit ? "ssm_dtc_2digit.json" : "ssm_dtc.json")) {
            byte[] b = new byte[16384];
            int n;
            while ((n = is.read(b)) > 0) bos.write(b, 0, n);
        }
        JSONArray arr = new JSONArray(bos.toString("UTF-8"));
        List<SsmLink.DtcDef> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            SsmLink.DtcDef d = new SsmLink.DtcDef();
            d.code = o.getString("code");
            String ru = o.optString("ru");
            d.text = ru.isEmpty() ? o.optString("desc") : ru;
            d.tmp = Integer.parseInt(o.getString("tmp").replace("0x", ""), 16);
            d.mem = Integer.parseInt(o.getString("mem").replace("0x", ""), 16);
            d.bit = o.getInt("bit");
            out.add(d);
        }
        return out;
    }
}
