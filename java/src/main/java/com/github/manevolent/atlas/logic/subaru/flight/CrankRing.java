package com.github.manevolent.atlas.logic.subaru.flight;

import com.github.manevolent.atlas.logic.subaru.Sh2eEmulator;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.Capture;
import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance.Edge;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/**
 * Bench-only SH-2E interval recorder. The caller supplies synchronization and
 * #1 firing TDC. No tooth interpolation, ECU connection, ROM image or hooks.
 * See firmware/atlasmod/tools/crank_recorder for the C source and file format.
 */
public final class CrankRing {
    public static final int CYCLES = 48, RAM_BYTES = 2328, SIZE = 2816;
    /** Static bound for this pinned SH-2E program including delay slots. Not a measured time. */
    public static final int MAX_INSTRUCTIONS = 125, STACK_BYTES = 20;
    public static final String CODE_SHA256 = "25b47c2597a923064ae8adf90475134be87f1d933d53a2460f5b194be71de0f6";
    private static final int ENTRY = 0x10000, RAM = 0xFFFF2000;
    private static final int SLOT_COUNT = 24, TICK_NS = 250, HASH_AT = SIZE - 32;
    private static final int CRNG = 0x43524e47, VERSION = 0x43524631; // CRNG, CRF1
    private static final HexFormat HEX = HexFormat.of();

    private CrankRing() {}

    /** memory is the raw ring followed by host provenance and checksum. Loaded files have zero run counters. */
    public record Result(byte[] memory, Capture capture, int maxStepsPerEdge, long steps,
                         String sourceSha256, long firstCycle) {
        public Result { memory = memory.clone(); }
        @Override public byte[] memory() { return memory.clone(); }
        public int cycles() { return CYCLES; }
    }

    /** The first 710° boundary initializes the timer. Request freeze at 20° of the final cycle. */
    public static Result run(Capture source) throws IOException {
        if (source == null) throw new IOException("Choose an indexed crank capture.");
        List<Edge> edges = source.edges();
        long last = edges.getLast().cycle(), first = last - (CYCLES - 1);
        if (edges.getLast().phaseDeg() != 710 || first <= edges.getFirst().cycle())
            throw new IOException("Include a 710° anchor and at least 48 complete cycles ending at 710°.");
        boolean full = edges.stream().anyMatch(e -> gap((int) e.phaseDeg()));
        Sh2eEmulator cpu = machine();
        MessageDigest hash = sha();
        hash.update((byte) (source.synthetic() ? 1 : 0));
        ByteBuffer tuple = ByteBuffer.allocate(17);
        long anchor = -1, previous = 0;
        int ordinal = -1, max = 0, result = 0;
        for (int i = 0; i < edges.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Crank recording stopped.");
            Edge e = edges.get(i);
            int deg = (int) e.phaseDeg();
            if (e.phaseDeg() % 10 != 0) throw bad(i, "expected a 10° slot");
            if (i > 0) {
                Edge a = edges.get(i - 1);
                int next = ((int) a.phaseDeg() + 10) % 720;
                if (!full) while (gap(next)) next += 10;
                if (deg != next || e.cycle() - a.cycle() != (next == 0 ? 1 : 0))
                    throw bad(i, "lost 10° or 36-2-2-2 phase");
                long ns = e.timeNs() - a.timeNs();
                if (ns % TICK_NS != 0) throw bad(i, "off the 4 MHz timer grid");
                long period = ns / TICK_NS * (((deg - (int) a.phaseDeg() + 720) % 720) == 10 ? 3 : 1);
                if (!acceptable(period, previous)) throw bad(i, "gap or abrupt change in tooth timing");
                previous = period;
            }
            tuple.clear().putLong(e.timeNs()).putLong(e.cycle()).put((byte) (deg / 10));
            hash.update(tuple.array());
            if (deg % 30 != 20 || (ordinal < 0 && deg != 710)) continue;
            if (deg == 710 && e.cycle() == first - 1) anchor = e.timeNs();
            cpu.setR(4, RAM);
            cpu.setR(5, (int) (e.timeNs() / TICK_NS));
            cpu.setR(6, ++ordinal);
            cpu.setR(7, 0x40 | (deg / 30) | (e.cycle() == last && deg == 20 ? 0x80 : 0));
            Sh2eEmulator.CallReport call;
            try {
                call = cpu.call(ENTRY, MAX_INSTRUCTIONS, true);
            } catch (Sh2eEmulator.EmuFault fault) {
                throw new IOException("Crank recorder execution stopped at edge " + (i + 1), fault);
            }
            max = Math.max(max, call.steps());
            result = call.r0();
            if (!call.clobberedRegs().isEmpty() || call.maxStackDepthBytes() > STACK_BYTES ||
                    call.steps() > MAX_INSTRUCTIONS ||
                    result != (i == edges.size() - 1 ? 1 : 0))
                throw bad(i, "SH-2E recorder rejected the sequence (status " + result + ")");
        }
        if (result != 1 || anchor < 0) throw new IOException("No complete 48-cycle freeze.");
        ByteBuffer image = ByteBuffer.allocate(SIZE);
        for (int n = 0; n < RAM_BYTES; n++) image.put((byte) cpu.readU8(RAM + n));
        byte[] name = source.name().getBytes(StandardCharsets.UTF_8);
        image.putInt(VERSION).put((byte) (source.synthetic() ? 1 : 0)).put((byte) (full ? 72 : 60))
                .putShort((short) name.length).putLong(first).putLong(anchor).put(hash.digest())
                .put(HEX.parseHex(CODE_SHA256));
        if (name.length > HASH_AT - image.position() || !source.name().equals(new String(name, StandardCharsets.UTF_8)))
            throw new IOException("Choose a shorter UTF-8 name for this capture.");
        image.put(name);
        image.position(HASH_AT).put(sha().digest(Arrays.copyOf(image.array(), HASH_AT)));
        return unpack(image.array(), max, cpu.totalSteps());
    }

    public static void write(Path path, Result result) throws IOException {
        byte[] data = result.memory();
        decode(data);
        Files.write(path, data, StandardOpenOption.CREATE_NEW);
    }

    public static Result read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("Choose a crank ring file.");
        try (var in = Files.newInputStream(path)) {
            return decode(in.readNBytes(SIZE + 1));
        }
    }

    public static Result decode(byte[] data) throws IOException {
        if (data == null || data.length != SIZE) throw new IOException("Expected a " + SIZE + "-byte .cring file.");
        return unpack(data.clone(), 0, 0);
    }

    private static Result unpack(byte[] data, int max, long steps) throws IOException {
        if (!MessageDigest.isEqual(sha().digest(Arrays.copyOf(data, HASH_AT)), Arrays.copyOfRange(data, HASH_AT, SIZE)))
            throw new IOException("Crank ring checksum mismatch.");
        ByteBuffer b = ByteBuffer.wrap(data);
        int magic = b.getInt(), ordinal = b.getInt(), timer = b.getInt(), lastPeriod = b.getInt();
        int next = b.getShort(), count = b.getShort();
        if (magic != CRNG || ordinal < CYCLES * SLOT_COUNT || ordinal > 200_000 || ordinal % SLOT_COUNT != 0 ||
                next != (ordinal / SLOT_COUNT) % CYCLES || count != CYCLES || b.getInt() != 0x00000100)
            throw new IOException("Expected a complete frozen ring with no lost edges.");
        b.position(RAM_BYTES);
        int version = b.getInt(), synthetic = b.get(), pattern = b.get(), len = Short.toUnsignedInt(b.getShort());
        long first = b.getLong(), time = b.getLong();
        byte[] source = new byte[32], code = new byte[32];
        b.get(source).get(code);
        if (version != VERSION || (synthetic != 0 && synthetic != 1) || (pattern != 60 && pattern != 72) ||
                !HEX.formatHex(code).equals(CODE_SHA256) || first < ordinal / SLOT_COUNT - CYCLES + 1 ||
                first > Long.MAX_VALUE - (CYCLES - 1) || time < 0 || len > HASH_AT - b.position())
            throw new IOException("Unsupported crank ring metadata.");
        String name = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data, b.position(), len)).toString();
        for (int p = b.position() + len; p < HASH_AT; p++)
            if (data[p] != 0) throw new IOException("Unrecognized crank ring extension.");
        List<Edge> edges = new ArrayList<>(CYCLES * SLOT_COUNT + 1);
        edges.add(new Edge(time, first - 1, 710));
        int previous = 0;
        for (int i = 0; i < CYCLES * SLOT_COUNT; ++i) {
            int slot = (next * SLOT_COUNT + i) % (CYCLES * SLOT_COUNT);
            int dt = Short.toUnsignedInt(b.getShort(24 + slot * 2));
            if (!acceptable(dt, previous) || time > Long.MAX_VALUE - (long) dt * TICK_NS)
                throw bad(i, "invalid interval in frozen ring");
            time += (long) dt * TICK_NS;
            edges.add(new Edge(time, first + i / SLOT_COUNT, 20 + 30 * (i % SLOT_COUNT)));
            previous = dt;
        }
        if (previous != lastPeriod || (int) (time / TICK_NS) != timer)
            throw new IOException("Final crank timestamp or interval does not match the ring header.");
        return new Result(data, new Capture(name, synthetic == 1, edges), max, steps, HEX.formatHex(source), first);
    }

    private static boolean acceptable(long ticks, long prev) {
        return ticks >= 1600 && ticks <= 65535 && (prev == 0 || (ticks * 4 >= prev * 3 && ticks * 4 <= prev * 5));
    }

    private static boolean gap(int deg) {
        return switch (deg % 360) {
            case 120, 130, 150, 160, 300, 310 -> true;
            default -> false;
        };
    }

    private static IOException bad(int edge, String detail) {
        return new IOException("Crank edge " + (edge + 1) + " • " + detail + ".");
    }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Sh2eEmulator machine() throws IOException {
        byte[] image = new byte[Sh2eEmulator.ROM_SIZE];
        try (var stream = CrankRing.class.getResourceAsStream("/sti/crank-recorder/v1.hex.txt")) {
            if (stream == null) throw new IOException("Missing SH-2E crank recorder.");
            String hex = new String(stream.readNBytes(1024), StandardCharsets.US_ASCII);
            byte[] code = HEX.parseHex(hex.replace("\r", "").replace("\n", ""));
            if (stream.read() != -1 || !HEX.formatHex(sha().digest(code)).equals(CODE_SHA256))
                throw new IOException("Crank recorder checksum mismatch.");
            System.arraycopy(code, 0, image, ENTRY, code.length);
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid SH-2E crank recorder.", malformed);
        }
        return new Sh2eEmulator(image);
    }
}
