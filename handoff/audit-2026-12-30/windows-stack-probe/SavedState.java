import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** Prints which register state Windows has enabled and how large a saved context with all of it is. Needs JDK 22. */
public class SavedState {
    public static void main(String[] args) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", arena);
            Linker linker = Linker.nativeLinker();
            long features = (long) linker.downcallHandle(
                kernel32.find("GetEnabledXStateFeatures").orElseThrow(),
                FunctionDescriptor.of(JAVA_LONG)).invokeExact();
            MemorySegment length = arena.allocate(JAVA_INT);
            int ignored = (int) linker.downcallHandle(
                kernel32.find("InitializeContext").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)).invokeExact(
                    MemorySegment.NULL, 0x0010005F, MemorySegment.NULL, length);
            boolean amx = (features & (1L << 18)) != 0;
            System.out.println("STATE features=0x" + Long.toHexString(features) + " amx=" + amx
                + " context=" + length.get(JAVA_INT, 0));
        }
    }
}
