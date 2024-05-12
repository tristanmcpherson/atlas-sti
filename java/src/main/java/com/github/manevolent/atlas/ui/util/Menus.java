package com.github.manevolent.atlas.ui.util;

import org.kordamp.ikonli.Ikon;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionListener;

public class Menus {

    public static JMenuItem item(Ikon ikon, String text, ActionListener actionListener) {
        JMenuItem menuItem = new JMenuItem(text);
        menuItem.setIcon(Icons.get(ikon, menuItem.getForeground()));
        menuItem.addActionListener(actionListener);
        return menuItem;
    }

    public static JMenuItem item(Ikon ikon, Color iconColor, String text, ActionListener actionListener) {
        JMenuItem menuItem = new JMenuItem(text);
        menuItem.setIcon(Icons.get(ikon, iconColor));
        menuItem.addActionListener(actionListener);
        return menuItem;
    }

    public static JMenuItem item(String text, ActionListener actionListener) {
        JMenuItem menuItem = new JMenuItem(text);
        menuItem.addActionListener(actionListener);
        return menuItem;
    }

}
