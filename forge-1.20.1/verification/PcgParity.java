import com.orbisnovus.terrain.core.Pcg64;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Digest actual RNG operations so a Java 17 port can be compared with the original Java 21 core. */
public final class PcgParity {
    public static void main(String[] args) throws Exception {
        long[] seeds = {0, 1, 42, 20261113L, 0x7fffffffL, 0xffffffffL, 0x100000000L, Long.MAX_VALUE, Long.MIN_VALUE, -1};
        long[] bounds = {0, 1, 2, 3, 15, 65535, 0x7fffffffL, 0xffffffffL, 0x100000000L, 0x10000000011L, Long.MAX_VALUE, -1};
        for (long seed : seeds) {
            Pcg64 random = new Pcg64(seed);
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            ByteBuffer value = ByteBuffer.allocate(8);
            for (int n = 0; n < 20000; n++) {
                put(hash, value, random.nextLong());
                put(hash, value, random.nextInt32());
                put(hash, value, Double.doubleToRawLongBits(random.nextDouble()));
                for (long bound : bounds) put(hash, value, random.interval(bound));
                if ((n & 31) == 0) {
                    int[] shuffled = new int[31];
                    for (int j = 0; j < shuffled.length; j++) shuffled[j] = j;
                    random.shuffle(shuffled);
                    for (int j : shuffled) put(hash, value, j);
                }
            }
            System.out.println(Long.toUnsignedString(seed) + " " + HexFormat.of().formatHex(hash.digest()));
        }
    }
    private static void put(MessageDigest hash, ByteBuffer value, long number) {
        value.clear(); value.putLong(number); hash.update(value.array());
    }
}
