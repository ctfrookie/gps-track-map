package io.github.ctfrookie.trackmap;

import android.location.Location;

/** 前台服务与 Activity 之间的一根线：服务采到点就丢过来。 */
final class LocationBus {

    interface Listener {
        void onLocation(Location loc);
    }

    private static volatile Listener listener;

    private LocationBus() {}

    static void set(Listener l) {
        listener = l;
    }

    static void clear(Listener l) {
        if (listener == l) listener = null;
    }

    static void publish(Location loc) {
        Listener l = listener;
        if (l != null) l.onLocation(loc);
    }
}
