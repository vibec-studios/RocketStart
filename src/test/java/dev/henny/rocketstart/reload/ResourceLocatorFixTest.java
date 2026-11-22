package dev.henny.rocketstart.reload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ResourceLocatorFixTest {
    @Test
    void onlyThePinnedClassFileIsReplaced() {
        for (String pin : ResourceLocatorFix.VERIFIED_SHA256) assertEquals(64, pin.length());
        String other = ResourceLocatorFix.sha256("other build".getBytes(StandardCharsets.UTF_8));
        assertFalse(ResourceLocatorFix.VERIFIED_SHA256.contains(other));
        assertEquals(null, ResourceLocatorFix.sha256(null));
    }

    //? if <26.2 {
    /*@Test
    void tuplesUseIdentityEquality() {
        assertTrue(ResourceLocatorFix.identityTuples(), "otherwise the linear listing is not equivalent and stays off");
        assertFalse(new net.minecraft.util.Tuple<>("a", "b").equals(new net.minecraft.util.Tuple<>("a", "b")));
    }

    @Test
    void linkedHashSetKeepsEveryTupleInListingOrderLikeTheArraySet() {
        java.util.Set<net.minecraft.util.Tuple<String, String>> original = new it.unimi.dsi.fastutil.objects.ObjectArraySet<>();
        java.util.Set<net.minecraft.util.Tuple<String, String>> linear =
                new it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<>();
        String[] listing = {"a", "b", "a", "c", "b"}; // the same path in several packs
        for (String name : listing) {
            original.add(new net.minecraft.util.Tuple<>(name, name + "-data"));
            linear.add(new net.minecraft.util.Tuple<>(name, name + "-data"));
        }
        java.util.List<String> originalNames = new java.util.ArrayList<>();
        for (net.minecraft.util.Tuple<String, String> tuple : original) originalNames.add(tuple.getA());
        java.util.List<String> linearNames = new java.util.ArrayList<>();
        for (net.minecraft.util.Tuple<String, String> tuple : linear) linearNames.add(tuple.getA());
        assertEquals(originalNames, linearNames);
        assertEquals(java.util.List.of(listing), linearNames);
    }
    *///?}

    //? if >=26.2 {
    @Test
    void withoutTupleTheOriginalAlwaysRuns() {
        assertFalse(ResourceLocatorFix.identityTuples());
        assertTrue(ResourceLocatorFix.locate(new Object(), "") == null);
    }
    //?}
}
