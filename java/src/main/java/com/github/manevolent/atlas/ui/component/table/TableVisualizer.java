package com.github.manevolent.atlas.ui.component.table;

import com.github.manevolent.atlas.graphics.Model;
import com.github.manevolent.atlas.graphics.Point3F;
import com.github.manevolent.atlas.model.Series;
import com.github.manevolent.atlas.model.Table;
import com.github.manevolent.atlas.ui.component.AtlasComponent;
import com.github.manevolent.atlas.ui.util.Layout;
import com.jogamp.opengl.*;
import com.jogamp.opengl.awt.GLJPanel;
import com.jogamp.opengl.glu.GLU;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;

import static com.github.manevolent.atlas.model.Axis.X;
import static com.github.manevolent.atlas.model.Axis.Y;
import static com.jogamp.opengl.GL.GL_MULTISAMPLE;

public class TableVisualizer extends AtlasComponent<GLJPanel, TableEditor>
        implements MouseListener, MouseWheelListener, GLEventListener, MouseMotionListener {
    private static final float heightScale = 0.25f;
    private static final Color wireColor = new Color(32, 32, 32);

    private final GLU glu = new GLU();

    private boolean needsUpdate = false;
    private Model primaryModel;
    private Model wireModel;

    private float y_rotation;
    private float x_rotation;
    private float scale = 0.75f;

    private Point previousMousePosition;

    protected TableVisualizer(TableEditor editor) {
        super(editor);
    }

    private Table getTable() {
        return getParent().getTable();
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
            public void update(Graphics graphics) {
                super.update(graphics);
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
        // Set up initial rotations
        x_rotation = 45f;
        Table table = getTable();
        if (table.hasAxis(Y)) {
            y_rotation = -45f;
        }
    }

    public void dataChanged() {
        if (!needsUpdate) {
            needsUpdate = true;
            SwingUtilities.invokeLater(() -> {
                getComponent().repaint();
            });
        }
    }

    private void updateModels(GL2 gl) {
        Table table = getTable();

        Series x_series = table.getSeries(X);
        Series y_series = table.getSeries(Y);

        int x_length = x_series != null ? x_series.getLength() : 1;
        int y_length = y_series != null ? y_series.getLength() : 1;

        if (primaryModel == null) {
            primaryModel = Model.genModel(gl, GL2.GL_QUADS);
        }
        if (wireModel == null) {
            wireModel = Model.genModel(gl, GL2.GL_LINES);
        }

        primaryModel.beginVertices();
        wireModel.beginVertices();

        for (int x = 0; x < x_length; x ++) {
            for (int y = 0; y < y_length; y ++) {
                primaryVertex(primaryModel, x, y);
                primaryVertex(primaryModel, x, y + 1);
                primaryVertex(primaryModel, x + 1, y + 1);
                primaryVertex(primaryModel, x + 1, y);

                primaryVertex(wireModel, x, y, wireColor);
                primaryVertex(wireModel, x, y + 1, wireColor);

                primaryVertex(wireModel, x, y + 1, wireColor);
                primaryVertex(wireModel, x + 1, y + 1, wireColor);

                primaryVertex(wireModel, x + 1, y + 1, wireColor);
                primaryVertex(wireModel, x + 1, y, wireColor);

                primaryVertex(wireModel, x + 1, y, wireColor);
                primaryVertex(wireModel, x, y, wireColor);
            }
        }

        primaryModel.endVertices(gl);
        wireModel.endVertices(gl);
    }

    @Override
    public void init(GLAutoDrawable g) {
        JPanel panel = getComponent();
        Color background = panel.getBackground();

        final GL2 gl = g.getGL().getGL2();

        gl.glLoadIdentity();

        updateModels(gl);

        gl.glClearColor(background.getRed() / 255f,
                background.getGreen() / 255f,
                background.getBlue() / 255f,
                background.getAlpha() / 255f);

        gl.glShadeModel(GL2.GL_SMOOTH);
        gl.glClearDepth(1.0f);
        gl.glEnable(GL2.GL_DEPTH_TEST);
        gl.glDepthFunc(GL2.GL_LEQUAL);
        gl.glHint(GL2.GL_PERSPECTIVE_CORRECTION_HINT, GL2.GL_NICEST);
        gl.glEnable(GL_MULTISAMPLE);
    }

    @Override
    public void dispose(GLAutoDrawable g) {
        GL2 gl = g.getGL().getGL2();

        if (primaryModel != null) {
            primaryModel.dispose(gl);
        }

        if (wireModel != null) {
            wireModel.dispose(gl);
        }
    }

    private void primaryVertex(Model model, int x, int y, Color color) {
        Table table = getTable();

        Series x_series = table.getSeries(X);
        Series y_series = table.getSeries(Y);

        int x_length = x_series != null ? x_series.getLength() : 1;
        int y_length = y_series != null ? y_series.getLength() : 1;

        float size = Math.max(x_length, y_length);

        float value;
        try {
            value = table.getCell(getParent().getCalibration(),
                    Math.max(0, Math.min(x_length - 1, x)),
                    Math.max(0, Math.min(y_length - 1, y)));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        float min = getParent().getMin();
        float max = getParent().getMax();
        float distance = max - min;

        if (color == null) {
            color = getParent().scaleValueColor(value);
        }

        float scaledValue = value - min;

        model.addVertex(
                new Point3F(x / (float) size, (scaledValue / distance) * heightScale, y / (float) size),
                new Point3F(color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f));
    }

    private void primaryVertex(Model model, int x, int y) {
        primaryVertex(model, x, y, null);
    }

    @Override
    public void display(GLAutoDrawable g) {
        Table table = getTable();
        Series x_series = table.getSeries(X);
        Series y_series = table.getSeries(Y);

        GLJPanel panel = getComponent();
        GL2 gl = g.getGL().getGL2();

        if (needsUpdate) {
            updateModels(gl);
            needsUpdate = false;
        }

        gl.glClear(GL2.GL_COLOR_BUFFER_BIT | GL2.GL_DEPTH_BUFFER_BIT);
        gl.glMatrixMode(GL2.GL_MODELVIEW);
        gl.glLoadIdentity();
        gl.glPushMatrix();

        int x_length = x_series != null ? x_series.getLength() : 1;
        int y_length = y_series != null ? y_series.getLength() : 1;
        float size = Math.max(x_length, y_length);

        float x_ratio = x_length / size;
        float y_ratio = y_length / size;

        gl.glTranslatef(-(x_ratio / 2f), -(heightScale / 2f), -3f);

        gl.glTranslatef(x_ratio / 2f, 0f, y_ratio / 2f);  // Move right and into the screen
        gl.glRotatef(x_rotation, 1f, 0f, 0f);
        gl.glRotatef(y_rotation, 0f, 1f, 0f);
        gl.glScalef(scale, scale, scale);
        gl.glTranslatef(-(x_ratio / 2f), 0f, -(y_ratio / 2f));  // Move right and into the screen

        gl.glLineWidth(2f);

        primaryModel.render(gl);
        wireModel.render(gl);

        gl.glPopMatrix();
        gl.glFlush();
    }

    @Override
    public void reshape(GLAutoDrawable g, int x, int y, int width, int height) {
        final GL2 gl = g.getGL().getGL2();
        if(height <= 0) {
            height = 1;
        }

        final float h = (float) width / (float) height;
        gl.glViewport( 0, 0, width, height);
        gl.glMatrixMode(GL2.GL_PROJECTION);
        gl.glLoadIdentity();
        glu.gluPerspective(45.0f, h, 1.0, 20.0);

        gl.glMatrixMode(GL2.GL_MODELVIEW);
        gl.glLoadIdentity();
    }

    @Override
    public void mouseClicked(MouseEvent e) {

    }

    @Override
    public void mousePressed(MouseEvent e) {
        previousMousePosition = e.getPoint();
    }

    @Override
    public void mouseReleased(MouseEvent e) {

    }

    @Override
    public void mouseEntered(MouseEvent e) {

    }

    @Override
    public void mouseExited(MouseEvent e) {

    }

    @Override
    public void mouseWheelMoved(MouseWheelEvent e) {
        scale -= (float) (e.getPreciseWheelRotation() / 10f);

        scale = Math.max(0.1f, Math.min(4f, scale));

        getComponent().revalidate();
        getComponent().repaint();
    }

    @Override
    public void mouseDragged(MouseEvent e) {
        if (previousMousePosition == null) {
            previousMousePosition = e.getPoint();
        }

        Point traveled = e.getPoint();

        x_rotation += (float) (traveled.getY() - previousMousePosition.getY()) / 10f;
        y_rotation -= (float) (traveled.getX() - previousMousePosition.getX()) / 10f;

        x_rotation = Math.max(0f, Math.min(90f, x_rotation));
        y_rotation = y_rotation % 360.0f;

        previousMousePosition = e.getPoint();

        getComponent().repaint();
    }

    @Override
    public void mouseMoved(MouseEvent e) {

    }
}
