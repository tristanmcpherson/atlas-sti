package com.github.manevolent.atlas.ui.component.table;

import com.github.manevolent.atlas.graphics.Model;
import com.github.manevolent.atlas.graphics.Point3F;
import com.github.manevolent.atlas.model.Calibration;
import com.github.manevolent.atlas.model.MemorySource;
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
    private static final float heightScale = 0.5f;
    private static final float axisSteps = 0.10f;
    private static final Color wireColor = new Color(32, 32, 32);
    private static final Color axisColor = new Color(128, 128, 128);

    private final GLU glu = new GLU();

    private boolean needsTableUpdate = false;
    private boolean needsAxisUpdate = false;

    private Model primaryModel;
    private Model wireModel;
    private Model axisModel_bottom;
    private Model axisModel_back;
    private Model axisModel_back_left;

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
        x_rotation = 30f;
        Table table = getTable();
        if (table.hasAxis(Y)) {
            y_rotation = -45f + 360f;
        }
    }

    public void dataChanged() {
        if (!needsTableUpdate || !needsAxisUpdate) {
            needsTableUpdate = needsAxisUpdate = true;
            SwingUtilities.invokeLater(() -> {
                getComponent().repaint();
            });
        }
    }

    private void updateModels(GL2 gl) throws IOException {
        updateTableModel(gl);
        updateAxisModels(gl);
    }

    private void updateTableModel(GL2 gl) throws IOException {
        Calibration calibration = getParent().getCalibration();
        if (calibration == null) {
            return;
        }

        Table table = getTable();
        Series data = table.getData();
        float min = data.getMin(calibration), max = data.getMax(calibration);

        Series x_series = table.getSeries(X);
        float x_min, x_max;
        if (x_series != null) {
            x_min = x_series.getMin(calibration);
            x_max = x_series.getMax(calibration);
        } else {
            x_min = 0;
            x_max = 1;
        }
        Series y_series = table.getSeries(Y);
        float y_min, y_max;
        if (y_series != null) {
            y_min = y_series.getMin(calibration);
            y_max = y_series.getMax(calibration);
        } else {
            y_min = 0;
            y_max = 1;
        }

        int x_length = x_series != null ? x_series.getLength() : 1;
        int y_length = y_series != null ? y_series.getLength() : 1;
        float size = Math.max(x_length, y_length);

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
                dataQuad(primaryModel, calibration,
                        x, x_length, x_min, x_max,
                        y, y_length, y_min, y_max,
                        min, max, null);

                dataWire(wireModel, calibration,
                        x, x_length, x_min, x_max,
                        y, y_length, y_min, y_max,
                        min, max, wireColor);
            }
        }

        primaryModel.endVertices(gl);
        wireModel.endVertices(gl);
    }

    private void updateAxisModels(GL2 gl) {
        Calibration calibration = getParent().getCalibration();
        if (calibration == null) {
            return;
        }

        Table table = getTable();
        Series data = table.getData();
        float min = data.getMin(calibration), max = data.getMax(calibration);

        Series x_series = table.getSeries(X);
        Series y_series = table.getSeries(Y);

        int x_length = x_series != null ? x_series.getLength() : 1;
        int y_length = y_series != null ? y_series.getLength() : 1;
        float size = Math.max(x_length, y_length);

        float x_axis_ratio = x_length / size;
        float y_axis_ratio = y_length / size;
        float v_axis_ratio = heightScale;

        float steps = axisSteps * (1 / scale);
        int x_axis_length = (int) Math.max(2, Math.min(16, Math.ceil(x_axis_ratio / steps))) - 1;
        int y_axis_length = (int) Math.max(2, Math.min(16, Math.ceil(y_axis_ratio / steps))) - 1;
        int v_axis_length = (int) Math.max(2, Math.min(16, Math.ceil(v_axis_ratio / steps))) - 1;

        // bottom
        if (axisModel_bottom == null) {
            axisModel_bottom = Model.genModel(gl, GL2.GL_LINES);
        }
        axisModel_bottom.beginVertices();
        for (int x = 0; x <= x_axis_length; x ++) {
            float pos_x = (x / (float)x_axis_length) * x_axis_ratio;
            float pos_y = 0;
            axisModel_bottom.addVertex(new Point3F(pos_x, pos_y, 0), new Point3F(axisColor));
            axisModel_bottom.addVertex(new Point3F(pos_x, pos_y, y_axis_ratio), new Point3F(axisColor));
        }
        for (int y = 0; y <= y_axis_length; y ++) {
            float pos_y = 0;
            float pos_z = (y / (float)y_axis_length) * y_axis_ratio;
            axisModel_bottom.addVertex(new Point3F(0, pos_y, pos_z), new Point3F(axisColor));
            axisModel_bottom.addVertex(new Point3F(x_axis_ratio, pos_y, pos_z), new Point3F(axisColor));
        }
        axisModel_bottom.endVertices(gl);

        // back
        if (axisModel_back == null) {
            axisModel_back = Model.genModel(gl, GL2.GL_LINES);
        }
        axisModel_back.beginVertices();
        for (int v = 0; v <= v_axis_length; v ++) {
            float pos_y = (v / (float)v_axis_length) * v_axis_ratio;
            float pos_z = 0;
            axisModel_back.addVertex(new Point3F(0, pos_y, pos_z), new Point3F(axisColor));
            axisModel_back.addVertex(new Point3F(x_axis_ratio, pos_y, pos_z), new Point3F(axisColor));
        }
        for (int x = 0; x <= x_axis_length; x ++) {
            float pos_x = (x / (float)x_axis_length) * x_axis_ratio;
            float pos_z = 0;
            axisModel_back.addVertex(new Point3F(pos_x, 0, pos_z), new Point3F(axisColor));
            axisModel_back.addVertex(new Point3F(pos_x, v_axis_ratio, pos_z), new Point3F(axisColor));
        }
        axisModel_back.endVertices(gl);

        // back left
        if (axisModel_back_left == null) {
            axisModel_back_left = Model.genModel(gl, GL2.GL_LINES);
        }
        axisModel_back_left.beginVertices();
        for (int v = 0; v <= v_axis_length; v ++) {
            float pos_x = 0;
            float pos_y = (v / (float)v_axis_length) * v_axis_ratio;
            axisModel_back_left.addVertex(new Point3F(pos_x, pos_y, 0), new Point3F(axisColor));
            axisModel_back_left.addVertex(new Point3F(pos_x, pos_y, y_axis_ratio), new Point3F(axisColor));
        }
        for (int y = 0; y <= y_axis_length; y ++) {
            float pos_x = 0;
            float pos_z = (y / (float)y_axis_length) * y_axis_ratio;
            axisModel_back_left.addVertex(new Point3F(pos_x, 0, pos_z), new Point3F(axisColor));
            axisModel_back_left.addVertex(new Point3F(pos_x, v_axis_ratio, pos_z), new Point3F(axisColor));
        }
        axisModel_back_left.endVertices(gl);
    }

    @Override
    public void init(GLAutoDrawable g) {
        JPanel panel = getComponent();
        Color background = panel.getBackground();

        final GL2 gl = g.getGL().getGL2();

        gl.glLoadIdentity();

        try {
            updateModels(gl);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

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

        if (axisModel_bottom != null) {
            axisModel_bottom.dispose(gl);
        }
        if (axisModel_back != null) {
            axisModel_back.dispose(gl);
        }
        if (axisModel_back_left != null) {
            axisModel_back_left.dispose(gl);
        }
    }

    private void dataWire(Model model, MemorySource source,
                          int x, int x_length, float x_min, float x_max,
                          int y, int y_length, float y_min, float y_max,
                          float min, float max,
                          Color color) throws IOException {
        dataVertex(model, source,
                x, x_length, x_min, x_max,
                y, y_length, y_min, y_max,
                min, max, color);

        dataVertex(model, source,
                x, x_length, x_min, x_max,
                y + 1, y_length, y_min, y_max,
                min, max, color);


        dataVertex(model, source,
                x, x_length, x_min, x_max,
                y + 1, y_length, y_min, y_max,
                min, max, color);

        dataVertex(model, source,
                x + 1, x_length, x_min, x_max,
                y + 1, y_length, y_min, y_max,
                min, max, color);


        dataVertex(model, source,
                x + 1, x_length, x_min, x_max,
                y + 1, y_length, y_min, y_max,
                min, max, color);

        dataVertex(model, source,
                x + 1, x_length, x_min, x_max,
                y, y_length, y_min, y_max,
                min, max, color);


        dataVertex(model, source,
                x + 1, x_length, x_min, x_max,
                y, y_length, y_min, y_max,
                min, max, color);

        dataVertex(model, source,
                x, x_length, x_min, x_max,
                y, y_length, y_min, y_max,
                min, max, color);
    }

    private void dataQuad(Model model, MemorySource source,
                          int x, int x_length, float x_min, float x_max,
                          int y, int y_length, float y_min, float y_max,
                          float min, float max,
                          Color color) throws IOException {
        dataVertex(model, source,
                x, x_length, x_min, x_max,
                y, y_length, y_min, y_max,
                min, max, color);
        dataVertex(model, source,
                x, x_length, x_min, x_max,
                y + 1, y_length, y_min, y_max,
                min, max, color);
        dataVertex(model, source,
                x + 1, x_length, x_min, x_max,
                y + 1, y_length, y_min, y_max,
                min, max, color);
        dataVertex(model, source,
                x + 1, x_length, x_min, x_max,
                y, y_length, y_min, y_max,
                min, max, color);
    }

    private void dataVertex(Model model, MemorySource source,
                            int x, int x_length, float x_min, float x_max,
                            int y, int y_length, float y_min, float y_max,
                            float min, float max,
                            Color color) throws IOException {
        Table table = getTable();
        Series x_axis = table.getSeries(X);
        Series y_axis = table.getSeries(Y);

        float size = Math.max(x_length, y_length);

        int safe_x = Math.max(0, Math.min(x_length - 1, x));
        int safe_y = Math.max(0, Math.min(y_length - 1, y));

        float value;
        try {
            value = table.getCell(getParent().getCalibration(), safe_x, safe_y);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        float x_value, y_value;
        if (x_axis != null) {
            x_value = x_axis.get(source, safe_x);
        } else {
            x_value = x;
        }
        if (y_axis != null) {
            y_value = y_axis.get(source, safe_y);
        } else {
            y_value = y;
        }

        if (color == null) {
            color = getParent().scaleValueColor(value);
        }

        float scaledValue = ratio(min, value, max);
        if (Float.isNaN(scaledValue)) {
            scaledValue = 0f;
        }

        float x_ratio = ratio(x_min, x_value, x_max);
        float y_ratio = ratio(y_min, y_value, y_max);

        float x_aspect_ratio = x_length / size;
        float y_aspect_ratio = y_length / size;

        model.addVertex(
                new Point3F(x_ratio * x_aspect_ratio, scaledValue * heightScale, y_ratio * y_aspect_ratio),
                new Point3F(color)
        );
    }

    private float ratio(float min, float value, float max) {
        float distance = max - min;
        return (value - min) / distance;
    }

    private void applyCameraRotation(GL2 gl, float x_ratio, float y_ratio) {
        gl.glTranslatef(x_ratio / 2f, 0f, y_ratio / 2f);  // Move right and into the screen
        gl.glRotatef(x_rotation, 1f, 0f, 0f);
        gl.glRotatef(y_rotation, 0f, 1f, 0f);
        gl.glScalef(scale, scale, scale);
        gl.glTranslatef(-(x_ratio / 2f), 0f, -(y_ratio / 2f));  // Move right and into the screen
    }

    @Override
    public void display(GLAutoDrawable g) {
        Table table = getTable();
        Series x_series = table.getSeries(X);
        Series y_series = table.getSeries(Y);

        GLJPanel panel = getComponent();
        GL2 gl = g.getGL().getGL2();

        if (needsTableUpdate) {
            try {
                updateTableModel(gl);
                needsTableUpdate = false;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        if (needsAxisUpdate) {
            updateAxisModels(gl);
            needsAxisUpdate = false;
        }

        gl.glClear(GL2.GL_COLOR_BUFFER_BIT | GL2.GL_DEPTH_BUFFER_BIT);
        gl.glMatrixMode(GL2.GL_MODELVIEW);
        gl.glLoadIdentity();

        int x_length = x_series != null ? x_series.getLength() : 1;
        int y_length = y_series != null ? y_series.getLength() : 1;
        float size = Math.max(x_length, y_length);

        float x_ratio = x_length / size;
        float y_ratio = y_length / size;

        gl.glTranslatef(-(x_ratio / 2f), -(heightScale / 2f), -3f);

        applyCameraRotation(gl, x_ratio, y_ratio);

        gl.glLineWidth(1f);
        axisModel_bottom.render(gl);

        gl.glPushMatrix();
        if (y_rotation >= 90f && y_rotation <= 270f) {
            gl.glTranslatef(0f, 0f, y_ratio);
        }
        axisModel_back.render(gl);
        gl.glPopMatrix();

        gl.glPushMatrix();
        if (y_rotation <= 180f) {
            gl.glTranslatef(x_ratio, 0f, 0f);
        }
        axisModel_back_left.render(gl);
        gl.glPopMatrix();

        primaryModel.render(gl);
        wireModel.render(gl);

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
        needsAxisUpdate = true;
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
        while (y_rotation < 0) y_rotation += 360f;
        y_rotation = y_rotation % 360.0f;

        previousMousePosition = e.getPoint();

        getComponent().repaint();
    }

    @Override
    public void mouseMoved(MouseEvent e) {

    }
}
