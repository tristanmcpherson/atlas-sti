package com.github.manevolent.atlas.ui.component.sti.flight;

import com.formdev.flatlaf.FlatDarculaLaf;
import com.github.manevolent.atlas.logic.subaru.flight.*;
import com.github.manevolent.atlas.logic.subaru.flight.FlightReplay.Rom;
import com.github.manevolent.atlas.ui.Editor;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static com.github.manevolent.atlas.ui.component.sti.flight.Style.*;

/** Also runs without an editor, device or Ghidra session. */
public final class FlightRecorder extends JPanel {
    private final JLabel status = label("", 12, DIM, false);
    private final JLabel source = label("", 14, FG, true);
    private final JLabel badge = cap("");
    private final JComboBox<Rom> roms = new JComboBox<>();
    private final JPanel cards = panel(new CardLayout(), null);
    private final List<JButton> tabs = new ArrayList<>();
    private final List<Path> samples = new ArrayList<>();
    private final JButton examples = button("Examples", this::examples);
    private final JButton cancel = button("Cancel", this::cancel);
    final TraceView trace;
    final ReplayView replay;
    final BalanceView balance;
    private SwingWorker<?,?> task;
    private Path directory;
    private int active;
    private boolean starting = true;

    public static void main(String[] args) throws IOException {
        if (args.length > 0 && args[0].equals("--report")) {
            FlightReport.run(args);
            return;
        }
        SwingUtilities.invokeLater(() -> {
            FlatDarculaLaf.setup();
            open(null, args.length > 0 ? Path.of(args[0]) : null);
        });
    }
    public static void open(Editor owner) { open(owner, null); }
    private static void open(Editor owner, Path initial) {
        var frame = new JFrame("Flight recorder   /   Atlas-STI");
        if (owner != null) frame.setIconImages(owner.getIconImages());
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var app = new FlightRecorder(owner, home());
        frame.setContentPane(app);
        Rectangle b = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        frame.setMinimumSize(new Dimension(Math.min(b.width, 1024), Math.min(b.height, 650)));
        frame.setSize(Math.min(b.width, 1370), Math.min(b.height, 860));
        frame.setLocationRelativeTo(owner);
        frame.setVisible(true);
        app.start(initial);
    }
    static Path home() {
        String exe = System.getProperty("jpackage.app-path");
        String override = System.getProperty("atlas.flight.home");
        if (override != null) return Path.of(override);
        return exe == null ? Path.of(".").toAbsolutePath() : Path.of(exe).getParent();
    }
    FlightRecorder(Editor owner, Path home) {
        super(new BorderLayout(0,12));
        setBackground(BG);
        setBorder(new EmptyBorder(14,18,9,18));
        var head = panel(new BorderLayout(12,0), null);
        var name = label("ATLAS", 20, FG, true);
        name.setIcon(new Mark()); name.setIconTextGap(9);
        var top = panel(new BorderLayout(), null);
        top.add(row(name,label("STI",20,CYAN,true),Box.createHorizontalStrut(10),
                label("Flight recorder",19,FG,false)),BorderLayout.WEST);
        var nav = row();
        for (String title : List.of("Recording", "SH-2E replay", "Crank balance")) {
            int page = tabs.size();
            var btn = button(title, () -> select(page));
            tabs.add(btn); nav.add(btn);
        }
        top.add(nav, BorderLayout.EAST);
        head.add(top, BorderLayout.NORTH);
        var file = panel(new BorderLayout(12,0), CARD);
        file.setBorder(new EmptyBorder(9,10,9,10));
        file.add(row(primary("Open log…", this::openFile),examples), BorderLayout.WEST);
        var info = panel(new BorderLayout(9,0), null);
        info.add(badge,BorderLayout.WEST);
        info.add(source);
        file.add(info);
        roms.setBackground(INSET); roms.setForeground(FG); roms.setFont(mono(14));
        roms.setPreferredSize(new Dimension(126,32));
        roms.setToolTipText("Only exact 2015 stock references pass the catalog digest check.");
        file.add(row(cap("ROM"),roms,button("Load ROM…",this::loadReference)), BorderLayout.EAST);
        var margin = panel(new BorderLayout(), null);
        margin.setBorder(new EmptyBorder(12,0,0,0)); margin.add(file);
        head.add(margin);
        add(head,BorderLayout.NORTH);
        var foot = panel(new BorderLayout(8,0), null);
        foot.add(status);
        foot.add(row(cancel, label("OFFLINE",11,CYAN,true),button("Guide", this::guide)),BorderLayout.EAST);
        cancel.setVisible(false);
        add(foot,BorderLayout.SOUTH);
        trace = new TraceView(this);
        replay = new ReplayView(this);
        balance = new BalanceView(this);
        cards.add(trace,"0"); cards.add(replay,"1"); cards.add(balance,"2");
        add(cards);
        for (var id : FlightReplay.IDS) {
            for (Path p : referencePaths(home, id)) {
                if (!Files.isRegularFile(p)) continue;
                try { addRom(Rom.read(p)); break; } catch (IOException ex) { warn(ex.getMessage()); }
            }
        }
        if (roms.getItemCount() > 0) roms.setSelectedIndex(0);
        if (owner != null && owner.getCalibration() != null && owner.getVariant() != null
                && FlightReplay.IDS.contains(owner.getVariant().getName())) {
            try { addRom(new Rom(owner.getCalibration().readFully())); }
            catch (IOException ex) { warn("Edited project ignored. Select an exact stock reference for replay."); }
        }
        roms.addActionListener(e -> {
            if (!starting) {
                replay.invalidateResult();
                balance.invalidateCpu();
                if (active == 1) replay.prepare();
                if (active == 2) balance.evaluate();
            }
        });
        Path dir = home.resolve("Examples");
        if (Files.isDirectory(dir)) {
            try (var files = Files.list(dir)) {
                files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".flight") || p.toString().endsWith(".bbox"))
                        .sorted().limit(30).forEach(samples::add);
            } catch (IOException ex) { warn(ex.getMessage()); }
        }
        setTransferHandler(new TransferHandler() {
            @Override public boolean canImport(TransferSupport s) { return s.isDataFlavorSupported(DataFlavor.javaFileListFlavor); }
            @Override public boolean importData(TransferSupport s) {
                if (!canImport(s)) return false;
                try {
                    var files = (List<?>)s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (files.size() != 1) { warn("Drop one recording at a time."); return false; }
                    load(((File)files.getFirst()).toPath());
                    return true;
                } catch (Exception e) { warn(e.getMessage()); return false; }
            }
        });
        trace.install(FlightDemo.example(), null);
        starting = false;
        select(0);
    }
    private static List<Path> referencePaths(Path home, String id) {
        var paths = new ArrayList<Path>();
        paths.add(home.resolve("References").resolve(id + ".hex"));
        String env = System.getenv("STI_ROM_DIR");
        if (env != null && !env.isBlank()) paths.add(Path.of(env).resolve(id + ".hex"));
        return paths;
    }
    void start(Path initial) {
        if (initial != null) load(initial);
        else if (!samples.isEmpty()) load(samples.getFirst());
    }
    private void addRom(Rom rom) {
        for (int i = 0; i < roms.getItemCount(); i++) if (roms.getItemAt(i).id().equals(rom.id())) {
            roms.setSelectedIndex(i); return;
        }
        roms.addItem(rom); roms.setSelectedItem(rom);
    }
    void select(int page) {
        if (active != page) cancel();
        trace.scope.pause(); replay.scope.pause(); balance.scope.pause();
        active = page;
        for (int i = 0; i < tabs.size(); i++) {
            var b = tabs.get(i);
            b.setBackground(i == page ? ACTIVE : BG);
            b.setForeground(i == page ? CYAN : DIM);
        }
        ((CardLayout)cards.getLayout()).show(cards, Integer.toString(page));
        if (page == 0) trace.describe();
        if (page == 1) replay.prepare();
        if (page == 2) balance.evaluate();
    }
    void describe(String type, String text, Color color) {
        badge.setText(type); badge.setForeground(color);
        source.setText(text); source.setToolTipText(text);
    }
    Rom rom() { return (Rom)roms.getSelectedItem(); }
    void loadReference() {
        Path path = choose(false,"Choose an unmodified 2015 stock reference", null, "hex", "bin");
        if (path != null) {
            try { addRom(Rom.read(path)); message("Catalog SHA-256 verified for " + rom().id()); }
            catch (Exception ex) { error(ex); }
        }
    }
    private void openFile() {
        Path path = choose(false,"Open recording",null,"csv","flight","bbox");
        if (path != null) load(path);
    }
    void load(Path path) {
        job("Opening " + path.getFileName(), () -> FlightIO.read(path), session -> {
            trace.install(session, path);
            select(0);
        });
    }
    private void examples() {
        JPopupMenu menu = new JPopupMenu();
        for (Path path : samples) {
            var item = new JMenuItem(path.getFileName().toString().replaceFirst("\\.(bbox|flight)$",""));
            item.addActionListener(e -> load(path)); menu.add(item);
        }
        if (!samples.isEmpty()) menu.addSeparator();
        var item = new JMenuItem("Synthetic engine sweep");
        item.addActionListener(e -> { cancel(); trace.install(FlightDemo.example(),null); select(0); });
        menu.add(item);
        menu.show(examples,0,examples.getHeight());
    }
    Path choose(boolean save, String title, String filename, String... types) {
        var chooser = new JFileChooser(directory == null ? null : directory.toFile());
        chooser.setDialogTitle(title);
        chooser.setFileFilter(new FileNameExtensionFilter(String.join(", ", types), types));
        if (filename != null) chooser.setSelectedFile(new File(filename));
        int result = save ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this);
        if (result != JFileChooser.APPROVE_OPTION) return null;
        var path = chooser.getSelectedFile().toPath();
        directory = path.getParent();
        if (save && !path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith("."+types[0]))
            path = path.resolveSibling(path.getFileName()+"."+types[0]);
        return path;
    }
    interface Writer { void save(Path p) throws IOException; }
    void save(String name, Writer work) {
        var path = choose(true,"Save a new file",name,name.substring(name.lastIndexOf('.')+1));
        if (path == null) return;
        message("Saving " + path.getFileName() + "…");
        // Exports own their immutable snapshot. Navigation cannot cancel a partially written file.
        Thread.ofPlatform().name("atlas-flight-save").start(() -> {
            try {
                publish(path,work);
                SwingUtilities.invokeLater(() -> message("Saved " + path));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> { if (isShowing()) error(ex); });
            }
        });
    }
    static void publish(Path path, Writer work) throws IOException {
        Path staging = Files.createTempDirectory(path.toAbsolutePath().getParent(), ".atlas-export-");
        Path file = staging.resolve("pending");
        try {
            work.save(file);
            Files.move(file, path);
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(staging);
        }
    }
    void message(String text) { status.setText(text); status.setToolTipText(text); status.setForeground(DIM); }
    void warn(String text) { message(text); status.setForeground(ORANGE); }
    private void error(Throwable e) {
        String msg = e instanceof FileAlreadyExistsException ? "File already exists. Choose another name." :
                Objects.toString(e.getMessage(), e.getClass().getSimpleName());
        warn(msg);
        JOptionPane.showMessageDialog(this, paragraph(msg,FG), "Flight recorder", JOptionPane.WARNING_MESSAGE);
    }
    void cancel() {
        if (task != null) {
            task.cancel(true); task = null; cancel.setVisible(false); message("Cancelled.");
        }
    }
    <T> void job(String description, Callable<T> worker, Consumer<T> done) {
        cancel();
        message(description + "…"); cancel.setVisible(true);
        task = new SwingWorker<T,Void>() {
            @Override protected T doInBackground() throws Exception { return worker.call(); }
            @Override protected void done() {
                if (task != this) return;
                task = null; cancel.setVisible(false);
                try { done.accept(get()); }
                catch (ExecutionException e) { error(e.getCause()); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                catch (CancellationException ignored) { message("Cancelled."); }
            }
        };
        task.execute();
    }
    @Override public void removeNotify() { cancel(); super.removeNotify(); }
    private void guide() {
        var text = new JTextArea("""
                RECORDING
                Open a raw Haltech NSP CSV, an Atlas SSM2 log, a 536-byte BBOX file or a .flight clip.
                Click a bookmark to jump. Drag on a trace to scrub. Scroll to zoom. Click a plot for
                keyboard controls. Use ← / → to step, Space for playback and Home / End to jump.
                Haltech overview uses a 50 ms grid. Native detail reads the original timestamps.
                Loaded bookmarks use ≥2,000 rpm, ≥140 kPa absolute and ≥60% throttle. They
                highlight observations, not fault thresholds. Lambda comparisons have no delay correction.

                SH-2E REPLAY
                Select a running sample in Recording. Use an exact AE5R100V or AE5R200V reference.
                Compare A with a changed B at the same inputs. This runs isolated code with modeled
                state. It cannot predict the physical engine response. No flash or write path exists
                in this workspace. Export the modeled rows or the actual 536-byte recorder memory.

                CRANK BALANCE
                Try the control and an attenuated cylinder. For your own data, load a reference and
                run with synchronized crank edges. CSV columns are source,time_ns,cycle,phase_deg.
                Source is capture or synthetic. Phase is absolute from #1 firing TDC over 720°.
                SSM2 roughness counts and knock signals cannot replace raw crank timestamps.
                """);
        text.setFont(font(14,false)); text.setEditable(false); text.setOpaque(false);
        JOptionPane.showMessageDialog(this,text,"Using the flight recorder",JOptionPane.PLAIN_MESSAGE);
    }
    private static final class Mark implements Icon {
        @Override public int getIconWidth() { return 38; }
        @Override public int getIconHeight() { return 28; }
        @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
            var g = (Graphics2D)graphics.create();
            quality(g); g.translate(x,y); g.setColor(CYAN);
            g.setStroke(new BasicStroke(3f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
            g.drawPolyline(new int[]{2,10,16,22,27,36}, new int[]{17,17,4,24,12,12},6);
            g.dispose();
        }
    }
}
