import java.io.FileOutputStream;
import java.io.PrintStream;
import java.util.concurrent.atomic.AtomicLong;

/** Fills the stack of a small thread and works in each frame on the way out, with nothing but the JDK. */
public class FullStack {
    static final AtomicLong worked = new AtomicLong();
    static PrintStream out;

    static int recurse(String work) {
        try {
            return recurse(work) + 1;
        } catch (StackOverflowError e) {
            try {
                work(work);
                worked.incrementAndGet();
            } catch (Throwable ignored) {
            }
            throw e;
        }
    }

    static void work(String kind) throws Exception {
        switch (kind) {
            case "throw" -> { throw new IllegalStateException("deep"); }
            case "format" -> String.format("%s %d", new IllegalStateException("deep"), System.nanoTime());
            case "write" -> { out.println("deep"); out.flush(); }
            case "lock" -> { synchronized (worked) { worked.notifyAll(); } }
            case "thread" -> { Thread t = new Thread(() -> { }); t.start(); t.join(); }
            // First uses of many classes, as a library's first call on a full stack has.
            case "load" -> {
                java.time.ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ISO_INSTANT);
                java.util.regex.Pattern.compile("(a|b)+").matcher("ab").matches();
                new java.math.BigDecimal("1.5").toPlainString();
                java.util.stream.IntStream.range(0, 3).mapToObj(i -> "x" + i).toList();
                new java.util.concurrent.ConcurrentSkipListMap<String, String>().put("a", "b");
            }
            default -> { }
        }
    }

    public static void main(String[] args) throws Exception {
        out = new PrintStream(new FileOutputStream(java.io.File.createTempFile("deep", ".txt")), true);
        for (int i = 0; i < Integer.parseInt(args[2]); i++) {
            Thread deep = new Thread(null, () -> {
                try { recurse(args[0]); } catch (StackOverflowError e) { }
            }, "deep", Long.parseLong(args[1]));
            deep.start();
            deep.join();
        }
        System.out.println("fine");
    }
}
