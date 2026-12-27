package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.Capture;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.Cylinder;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.Edge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CrankRingTest {
    @Test
    void compressedReferenceAndEverySyntheticRunPreserveTheFinding() throws Exception {
        var ref = CrankRing.run(CrankBalance.demoReference());
        assertEquals(138, ref.firstCycle());
        assertTrue(ref.maxStepsPerEdge() > 0 && ref.maxStepsPerEdge() <= CrankRing.MAX_INSTRUCTIONS);
        assertTrue(ref.steps() > ref.capture().edges().size());
        for (int n = 0; n <= 4; n++) {
            var input = CrankBalance.demoRun(n);
            var result = CrankRing.run(input);
            assertTrue(result.capture().synthetic());
            assertEquals(input.name(), result.capture().name());
            assertEquals(1153, result.capture().edges().size());
            var expected = input.edges().stream().filter(e ->
                    (e.cycle() >= result.firstCycle() && e.phaseDeg() % 30 == 20)
                    || (e.cycle() == result.firstCycle() - 1 && e.phaseDeg() == 710)).toList();
            assertEquals(expected, result.capture().edges());
            var report = CrankBalance.compare(ref.capture(), CrankRing.decode(result.memory()).capture());
            assertTrue(report.usable(), report.message());
            assertEquals(47, report.matchedCycles());
            assertEquals(n == 0 ? List.of() : List.of(n),
                    report.cylinders().stream().filter(Cylinder::flagged).map(Cylinder::number).toList());
        }
    }

    private static Capture grid(int ticks) {
        var edges = new ArrayList<Edge>();
        long start = ((1L << 32) - 110L * ticks) * 250L + 73; // counter wraps inside the ring
        for (int i = 0; i < 49 * 72; i++)
            edges.add(new Edge(start + 250L * ticks * i, 100L + i / 72, i % 72 * 10));
        return new Capture("10° fixture", false, edges);
    }

    @Test
    void fullEncoderWrapsUnsignedCounterAndPreservesTimeOrigin(@TempDir Path dir) throws Exception {
        var source = grid(21845); // 3 × 21,845 = 65,535 ticks, the largest representable interval
        var ring = CrankRing.run(source);
        assertEquals(48, ring.cycles());
        assertEquals(101, ring.firstCycle());
        var file = dir.resolve("offline.cring");
        CrankRing.write(file, ring);
        assertThrows(FileAlreadyExistsException.class, () -> CrankRing.write(file, ring));
        var reopened = CrankRing.read(file);
        assertEquals(0, reopened.steps());
        assertFalse(reopened.capture().synthetic());
        assertEquals(source.name(), reopened.capture().name());
        assertEquals(source.edges().get(71), reopened.capture().edges().getFirst());
        assertEquals(source.edges().getLast(), reopened.capture().edges().getLast());
        assertEquals(ring.sourceSha256(), reopened.sourceSha256());
        assertArrayEquals(ring.memory(), reopened.memory());
        assertEquals(65535, Short.toUnsignedInt(ByteBuffer.wrap(reopened.memory()).getShort(24)));
        assertThrows(IOException.class, () -> CrankRing.run(grid(21846)));
    }

    @Test
    void rejectsLossEvenOutsideRetainedCyclesAndEvenWhenTimerWrapWouldHideIt() {
        var source = CrankBalance.demoReference().edges();
        var missing = new ArrayList<>(source);
        missing.remove(31); // A non-retained early tooth, still required for a clean recording.
        assertThrows(IOException.class, () -> CrankRing.run(new Capture("lost", true, missing)));
        long oneTooth = source.get(900).timeNs() - source.get(899).timeNs();
        for (long offset : new long[]{1, oneTooth, (1L << 32) * 250L}) {
            var bad = new ArrayList<>(source);
            for (int k = 900; k < bad.size(); k++) {
                var edge = bad.get(k);
                bad.set(k, new Edge(edge.timeNs() + offset, edge.cycle(), edge.phaseDeg()));
            }
            assertThrows(IOException.class, () -> CrankRing.run(new Capture("jump", true, bad)), "Offset " + offset);
        }
        assertThrows(IOException.class, () -> CrankRing.run(
                new Capture("early", true, source.subList(0, 48 * 60))));
        assertThrows(IOException.class, () -> CrankRing.run(
                new Capture("partial", true, source.subList(0, source.size() - 1))));
    }

    @Test
    void rejectsDamageUnsupportedMetadataAndImpossibleStateEvenWithUpdatedChecksum() throws Exception {
        var ring = CrankRing.run(grid(2000));
        byte[] image = ring.memory();
        image[0] = 0; // Callers cannot alter retained RAM through the returned array.
        assertThrows(IOException.class, () -> CrankRing.decode(image));
        assertThrows(IOException.class, () -> CrankRing.decode(Arrays.copyOf(ring.memory(), image.length - 1)));
        assertThrows(IOException.class, () -> CrankRing.decode(Arrays.copyOf(ring.memory(), image.length + 1)));
        for (int position : new int[]{8, 17, 22, 23, 24, CrankRing.RAM_BYTES + 4}) {
            byte[] bad = ring.memory();
            bad[position] ^= (byte) 0x80;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(bad, bad.length - 32));
            System.arraycopy(digest, 0, bad, bad.length - 32, 32);
            assertThrows(IOException.class, () -> CrankRing.decode(bad), "Byte " + position);
        }
    }
}
