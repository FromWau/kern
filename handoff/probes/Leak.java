import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
/** A lock of its own with finally, against a monitor: is it given back when the JIT must make an object again on a full heap? */
public class Leak {
    volatile int held; static final AtomicIntegerFieldUpdater<Leak> H = AtomicIntegerFieldUpdater.newUpdater(Leak.class, "held");
    static class Node { long a, b, c, d; Object e; Node(Object e, long a) { this.e = e; this.a = a; } }
    static class Rare extends Leak { }
    static Object sink; static int[] big; static boolean trap; long sum;
    int locked(Object e, long x) {
        while (!H.compareAndSet(this, 0, 1)) { }
        try {
            Node n = new Node(e, x);             // scalar replaced
            if (trap) { sink = n; sum++; }       // never taken while warm: an uncommon trap
            return (int) (n.a + sum);
        } finally { held = 0; }
    }
    synchronized int monitor(Object e, long x) { Node n = new Node(e, x); if (trap) { sink = n; sum++; } return (int) (n.a + sum); }
    public static void main(String[] args) throws Exception {
        Leak l = new Leak(); long s = 0; Object o = new Object();
        for (int i = 0; i < 2_000_000; i++) { s += l.locked(o, i); s += l.monitor(o, i); }
        Thread.sleep(300);
        Object hog = null; int size = 1 << 20;
        while (true) try { hog = new Object[] { hog, new byte[size] }; } catch (OutOfMemoryError x) { if (size <= 16) break; size /= 4; }
        while (true) try { hog = new Object[] { hog }; } catch (OutOfMemoryError x) { break; }
        trap = true;
        String r1 = "returned", r2 = "returned";
        try { l.locked(o, 1); } catch (OutOfMemoryError x) { r1 = "threw OutOfMemoryError"; }
        int heldAfter = l.held; boolean free;
        try { l.monitor(o, 1); } catch (OutOfMemoryError x) { r2 = "threw OutOfMemoryError"; }
        sink = hog; hog = null; sink = null;
        final boolean[] got = { false }; Thread t = new Thread(() -> { synchronized (l) { got[0] = true; } }); t.start(); t.join(1000);
        System.out.println("own lock: " + r1 + ", held afterwards = " + heldAfter + " | monitor: " + r2 + ", free afterwards = " + got[0]);
        System.exit(0);
    }
}
