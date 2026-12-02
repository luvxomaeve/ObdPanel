package ru.obdpanel;

import java.util.HashMap;
import java.util.Map;

/** Память последних показаний для графиков: по кольцевому буферу на каждый параметр. */
public class History {
    private static final int SIZE = 8192;

    public static class Series {
        final long[] t = new long[SIZE];
        final float[] v = new float[SIZE];
        int head, count;

        void add(long time, float value) {
            t[head] = time;
            v[head] = value;
            head = (head + 1) % SIZE;
            if (count < SIZE) count++;
        }

        /** Номер самой старой точки не раньше since, считая от самой старой в буфере (0..count). */
        public int firstSince(long since) {
            int lo = 0, hi = count;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (time(mid) < since) lo = mid + 1;
                else hi = mid;
            }
            return lo;
        }

        public int size() {
            return count;
        }

        private int at(int i) {
            return ((head - count + i) % SIZE + SIZE) % SIZE;
        }

        public long time(int i) {
            return t[at(i)];
        }

        public float value(int i) {
            return v[at(i)];
        }
    }

    private final Map<Integer, Series> all = new HashMap<>();

    public void add(int id, long time, double value) {
        Series s = all.get(id);
        if (s == null) {
            s = new Series();
            all.put(id, s);
        }
        s.add(time, (float) value);
    }

    public Series get(int id) {
        return all.get(id);
    }

    public void clear() {
        all.clear();
    }
}
