package com.github.manevolent.atlas.ui.component.sti.flight;

import com.github.manevolent.atlas.logic.subaru.flight.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.FutureTask;
import java.util.function.*;

import static org.junit.jupiter.api.Assertions.*;

/** Paint the production Swing tree without a desktop, adapter or global key/mouse events. */
class FlightRecorderTest {
    @TempDir Path folder;

    @Test void publishCannotClobberAnExistingExportOrExposeFailedWrites() throws Exception {
        Path dest = folder.resolve("sample.flight");
        assertThrows(IOException.class, () -> FlightRecorder.publish(dest, p -> {
            Files.writeString(p,"partial"); throw new IOException("fixture");
        }));
        assertFalse(Files.exists(dest));
        Files.writeString(dest,"untouched");
        assertThrows(FileAlreadyExistsException.class,
                () -> FlightRecorder.publish(dest,p -> Files.writeString(p,"replacement")));
        assertEquals("untouched",Files.readString(dest));
        try (var files = Files.list(folder)) { assertEquals(1,files.count()); }
    }

    @Test @EnabledIfEnvironmentVariable(named="STI_ROM_DIR",matches=".+")
    void navigateFromTraceToMemoryAndFrozenCrankComparison() throws Exception {
        var app = swing(() -> new FlightRecorder(null,folder));
        var session = FlightDemo.example();
        var focus = FlightEvents.focus(session,FlightEvents.find(session));
        assertEquals(focus.ms(),swing(()->app.trace.scope.cursor()));
        assertEquals("AE5R100V",swing(()->app.rom().id()));
        click(app,"Replay here  →");
        awaitText(app,"Low fuel pressure");
        assertTrue(swing(() -> app.replay.scope.cursor())>focus.ms());
        paint(app,1024,620);
        choose(app,"FBKC pulse");
        awaitText(app,"Knock correction");
        assertEquals(focus.ms(),swing(() -> app.replay.scope.cursor()));
        choose(app,"E10 comparison");
        awaitText(app,"No recorder trigger");
        click(app,"Crank balance");
        awaitText(app,"Cylinder 4 shifted");
        choose(app,"Factory RPM");
        assertTrue(swing(() -> app.balance.scope.to()-app.balance.scope.from())<=250);
        choose(app,"48-cycle buffer");
        awaitText(app,"47 of 47 cycles matched");
        choose(app,"Control");
        awaitText(app,"No persistent shift");
        choose(app,"Crank response");
        awaitText(app,"184 of 184 cycles matched");
        choose(app,"AE5R200V");
        awaitText(app,"STOCK SH-2E   /   AE5R200V");
        paint(app,1320,804);
        click(app,"Recording");
        assertEquals(focus.ms(),swing(()->app.trace.scope.cursor()));
        click(app,"›");
        assertTrue(swing(()->app.trace.scope.cursor())>focus.ms());
    }

    private static <T> T swing(Supplier<T> supplier) throws Exception {
        FutureTask<T> task = new FutureTask<>(supplier::get);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }
    private static void paint(FlightRecorder app,int width,int height) throws Exception {
        swing(() -> {
            app.setSize(width,height);
            for (int i=0;i<3;i++) layout(app);
            var graphics = new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB).createGraphics();
            try { app.printAll(graphics); } finally { graphics.dispose(); }
            return null;
        });
    }
    private static void layout(Container c) {
        c.doLayout();
        for (var item : c.getComponents()) if (item instanceof Container nested) layout(nested);
    }
    private static boolean find(Container parent,Predicate<Component> match) {
        for (Component child : parent.getComponents()) if (child.isVisible()) {
            if (match.test(child)) return true;
            if (child instanceof Container c && find(c,match)) return true;
        }
        return false;
    }
    private static void click(Container parent,String text) throws Exception {
        assertTrue(swing(() -> find(parent,c -> {
            if (c instanceof JButton b && text.equals(b.getText())) { b.doClick(0); return true; }
            return false;
        })),text);
    }
    private static void choose(Container parent,String item) throws Exception {
        assertTrue(swing(() -> find(parent,c -> {
            if (c instanceof JComboBox<?> box) {
                for (int i=0;i<box.getItemCount();i++)
                    if (item.equals(box.getItemAt(i).toString())) { box.setSelectedIndex(i); return true; }
            }
            return false;
        })),item);
    }
    private static void awaitText(Container parent,String s) throws Exception {
        long deadline = System.nanoTime()+5_000_000_000L;
        while (System.nanoTime()<deadline) {
            if (swing(() -> find(parent,c -> c instanceof JLabel l && s.equals(l.getText())))) return;
            Thread.sleep(15);
        }
        fail("Timed out waiting for " + s);
    }
}
