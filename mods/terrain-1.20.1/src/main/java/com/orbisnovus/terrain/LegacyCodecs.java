package com.orbisnovus.terrain;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import java.util.List;
/** Bounded lists for the 1.20.1 data codec. */
public final class LegacyCodecs {
    public static <A> Codec<List<A>> boundedList(Codec<A> element, int min, int max) {
        return element.listOf().flatXmap(list -> check(list, min, max), list -> check(list, min, max));
    }
    private static <A> DataResult<List<A>> check(List<A> values, int min, int max) {
        return values.size() < min || values.size() > max
            ? DataResult.error(() -> "Expected between " + min + " and " + max + " values") : DataResult.success(values);
    }
    private LegacyCodecs() {}
}
