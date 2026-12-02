package ru.obdpanel;

import java.util.ArrayList;
import java.util.List;

/**
 * Профили экрана: в каждом свой набор из трёх стрелочных приборов и своих плиток.
 * Хранятся одной строкой в настройках.
 */
public class Profiles {
    /** «Подобрать самому»: третий прибор — наддув, а если его нет — температура ОЖ. */
    public static final int AUTO = -1;
    public static final int MAX_TILES = 12;

    public interface Has {
        boolean has(int id);
    }

    public static class Profile {
        public String name;
        public final int[] dials = new int[3];
        /** null — плитки подбираются сами: все доступные параметры, которых нет на приборах. */
        public List<Integer> tiles;

        Profile(String name, int d0, int d1, int d2, int... tiles) {
            this.name = name;
            dials[0] = d0;
            dials[1] = d1;
            dials[2] = d2;
            if (tiles != null) {
                this.tiles = new ArrayList<>();
                for (int t : tiles) this.tiles.add(t);
            }
        }
    }

    public final List<Profile> list = new ArrayList<>();
    public int current;

    public static Profiles defaults() {
        Profiles p = new Profiles();
        p.list.add(new Profile("Основной", Ids.SPEED, Ids.RPM, AUTO, (int[]) null));
        p.list.add(new Profile("Турбо", Ids.BOOST, Ids.RPM, Ids.AFR,
                Ids.KNOCK, Ids.INJ_DUTY, Ids.INTAKE, Ids.COOLANT, Ids.THROTTLE, Ids.TIMING));
        p.list.add(new Profile("Температуры", Ids.COOLANT, Ids.RPM, Ids.ATF,
                Ids.INTAKE, Ids.OIL_TEMP, Ids.VOLTAGE, Ids.FUEL_NOW, Ids.FUEL_AVG));
        return p;
    }

    public Profile cur() {
        if (current < 0 || current >= list.size()) current = 0;
        return list.get(current);
    }

    public String serialize() {
        StringBuilder sb = new StringBuilder();
        sb.append(current);
        for (Profile p : list) {
            sb.append('\n').append(p.name.replace('\t', ' ').replace('\n', ' ')).append('\t')
                    .append(p.dials[0]).append(',').append(p.dials[1]).append(',').append(p.dials[2]).append('\t');
            if (p.tiles == null) {
                sb.append('*');
            } else {
                for (int i = 0; i < p.tiles.size(); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(p.tiles.get(i));
                }
            }
        }
        return sb.toString();
    }

    /** Разбирает сохранённую строку; при любой ошибке возвращает профили по умолчанию. */
    public static Profiles parse(String s) {
        if (s == null || s.isEmpty()) return defaults();
        try {
            String[] lines = s.split("\n");
            Profiles p = new Profiles();
            p.current = Integer.parseInt(lines[0].trim());
            for (int i = 1; i < lines.length; i++) {
                String[] f = lines[i].split("\t", -1);
                String[] d = f[1].split(",");
                Profile pr = new Profile(f[0], Integer.parseInt(d[0]), Integer.parseInt(d[1]),
                        Integer.parseInt(d[2]), (int[]) null);
                if (!f[2].equals("*")) {
                    pr.tiles = new ArrayList<>();
                    if (!f[2].isEmpty()) for (String t : f[2].split(",")) pr.tiles.add(Integer.parseInt(t));
                }
                p.list.add(pr);
            }
            if (p.list.isEmpty()) return defaults();
            p.cur();
            return p;
        } catch (RuntimeException e) {
            return defaults();
        }
    }

    /** Какие три параметра показывать на приборах для этой машины (has == null — машина ещё не подключена). */
    public int[] dials(Has has) {
        Profile p = cur();
        int[] r = p.dials.clone();
        for (int i = 0; i < 3; i++) {
            if (r[i] == AUTO) r[i] = has != null && !has.has(Ids.BOOST) ? Ids.COOLANT : Ids.BOOST;
        }
        return r;
    }

    /** Какие плитки показывать: заданный список (только то, что машина отдаёт) или автоматический подбор. */
    public List<Integer> tiles(Has has) {
        Profile p = cur();
        int[] d = dials(has);
        List<Integer> out = new ArrayList<>();
        if (p.tiles != null) {
            for (int id : p.tiles) {
                if ((has == null || has.has(id)) && out.size() < MAX_TILES) out.add(id);
            }
            return out;
        }
        for (Params.P q : Params.ALL) {
            if (q.id == d[0] || q.id == d[1] || q.id == d[2]) continue;
            if (has == null ? out.size() < 6 && isCommon(q.id) : has.has(q.id)) {
                if (out.size() < MAX_TILES) out.add(q.id);
            }
        }
        return out;
    }

    private static boolean isCommon(int id) {
        return id == Ids.COOLANT || id == Ids.VOLTAGE || id == Ids.FUEL_NOW || id == Ids.FUEL_AVG
                || id == Ids.AFR || id == Ids.INTAKE || id == Ids.THROTTLE || id == Ids.ATF;
    }

    /** Фиксирует автоматически подобранные плитки, чтобы их можно было менять по одной. */
    private void materialize(Has has) {
        Profile p = cur();
        if (p.tiles == null) p.tiles = tiles(has);
    }

    public void setDial(int slot, int id) {
        cur().dials[slot] = id;
    }

    public void replaceTile(Has has, int oldId, int newId) {
        materialize(has);
        List<Integer> t = cur().tiles;
        int at = t.indexOf(oldId);
        t.remove((Integer) newId);
        if (at >= 0 && at <= t.size()) {
            at = Math.min(at, t.size());
            if (t.contains(oldId)) t.set(t.indexOf(oldId), newId);
            else t.add(at, newId);
        } else {
            t.add(newId);
        }
    }

    public void removeTile(Has has, int id) {
        materialize(has);
        cur().tiles.remove((Integer) id);
    }

    public void setTiles(List<Integer> ids) {
        cur().tiles = new ArrayList<>(ids);
    }

    public void resetTiles() {
        cur().tiles = null;
    }

    public void add(String name) {
        Profile c = cur();
        Profile p = new Profile(name, c.dials[0], c.dials[1], c.dials[2], (int[]) null);
        if (c.tiles != null) p.tiles = new ArrayList<>(c.tiles);
        list.add(p);
        current = list.size() - 1;
    }

    public boolean removeCurrent() {
        if (list.size() <= 1) return false;
        list.remove(current);
        current = 0;
        return true;
    }
}
