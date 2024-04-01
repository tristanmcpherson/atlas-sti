package com.github.manevolent.atlas.ui.component.table;

import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.ui.component.AtlasComponent;
import com.github.manevolent.atlas.ui.util.Colors;
import com.github.manevolent.atlas.ui.util.Fonts;
import com.github.manevolent.atlas.ui.util.Layout;
import com.jogamp.opengl.GLCapabilities;
import com.jogamp.opengl.GLEventListener;
import com.jogamp.opengl.GLProfile;
import com.jogamp.opengl.awt.GLJPanel;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.awt.event.MouseWheelListener;

public abstract class TableVisualizer extends AtlasComponent<GLJPanel, TableEditor>
        implements MouseListener, MouseWheelListener, GLEventListener, MouseMotionListener {
    private static final Font labelFont = Fonts.getTextFont();
    private final String name;

    protected TableVisualizer(TableEditor editor, String name) {
        super(editor);
        this.name = name;
    }

    protected Table getTable() {
        return getParent().getTable();
    }

    protected Calibration getCalibration() {
        return getParent().getCalibration();
    }

    @Override
    protected GLJPanel newComponent() {
        GLProfile profile = GLProfile.get(GLProfile.GL2);
        GLCapabilities glcapabilities = new GLCapabilities(profile);

        glcapabilities.setBackgroundOpaque(true);
        glcapabilities.setDoubleBuffered(true);
        glcapabilities.setSampleBuffers(true);
        glcapabilities.setNumSamples(2);

        GLJPanel panel = new GLJPanel(glcapabilities) {
            @Override
            public void paint(Graphics g) {
                super.paint(g);
                paintOverlay(g);
            }
        };

        panel.setBackground(panel.getBackground().darker());
        panel.setMinimumSize(new Dimension(0, 0));
        panel.addGLEventListener(this);
        panel.addMouseListener(this);
        panel.addMouseWheelListener(this);
        panel.addMouseMotionListener(this);
        Layout.matteBorder(0, 1, 0, 0, Color.GRAY.darker(), panel);

        return panel;
    }

    @Override
    protected void initComponent(GLJPanel component) {

    }

    protected void paintOverlay(Graphics g) {
        JComponent component = getComponent();
        int height = g.getFontMetrics(labelFont).getHeight();

        Insets insets = getComponent().getInsets();
        int widthSubtract = insets.right - insets.left;
        int heightSubtract = insets.top - insets.bottom;

        g.translate(component.getInsets().left, component.getInsets().top);

        g.setColor(Colors.withAlpha(Color.BLACK.darker(), 64));
        g.fillRect(0, 0, component.getWidth() - widthSubtract, height + 5);

        g.setColor(Fonts.getTextColor());
        g.drawString(name, 5, height);
    }
}
