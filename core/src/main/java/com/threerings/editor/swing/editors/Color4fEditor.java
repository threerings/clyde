//
// $Id$
//
// Clyde library - tools for developing networked games
// Copyright (C) 2005-2012 Three Rings Design, Inc.
// http://code.google.com/p/clyde/
//
// Redistribution and use in source and binary forms, with or without modification, are permitted
// provided that the following conditions are met:
//
// 1. Redistributions of source code must retain the above copyright notice, this list of
//    conditions and the following disclaimer.
// 2. Redistributions in binary form must reproduce the above copyright notice, this list of
//    conditions and the following disclaimer in the documentation and/or other materials provided
//    with the distribution.
//
// THIS SOFTWARE IS PROVIDED BY THE AUTHOR ``AS IS'' AND ANY EXPRESS OR IMPLIED WARRANTIES,
// INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A
// PARTICULAR PURPOSE ARE DISCLAIMED.  IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY DIRECT,
// INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED
// TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
// INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT
// LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
// SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

package com.threerings.editor.swing.editors;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;

import javax.swing.JButton;
import javax.swing.JColorChooser;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import javax.swing.plaf.basic.BasicButtonUI;

import com.threerings.editor.swing.DraggableSpinner;
import com.threerings.editor.swing.PropertyEditor;

import com.threerings.opengl.renderer.Color4f;

/**
 * Editor for color properties.
 */
public class Color4fEditor extends PropertyEditor
  implements ActionListener, ChangeListener
{
  // documentation inherited from interface ActionListener
  public void actionPerformed (ActionEvent event)
  {
    if (_chooser == null) {
      _chooser = new JColorChooser();
      // the chooser's own alpha slider sets the alpha too, kept in step with the spinner;
      // without an alpha, the slider would only mislead
      for (var panel : _chooser.getChooserPanels()) {
        panel.setColorTransparencySelectionEnabled(hasAlpha());
      }
      _chooser.getSelectionModel().addChangeListener(this);
      _dialog = JColorChooser.createDialog(
        this, getPropertyLabel(), false, _chooser, null, null);
    }
    Color4f color = (Color4f)_property.get(_object);
    _chooser.setColor(color.getColor(hasAlpha()));
    _dialog.setVisible(true);
  }

  // documentation inherited from interface ChangeListener
  public void stateChanged (ChangeEvent event)
  {
    Color4f ocolor = (Color4f)_property.get(_object), ncolor;
    boolean fromSpinner = (event.getSource() == _spinner);
    if (fromSpinner) {
      ncolor = new Color4f(
        ocolor.r, ocolor.g, ocolor.b, ((Number)_spinner.getValue()).floatValue());

    } else { // source == _chooser.getSelectionModel()
      // the chooser holds 8 bits a channel: take only those it changed, so the others (and
      // its echoes of our own changes) keep their exact values
      Color chosen = _chooser.getColor();
      ncolor = new Color4f(
        mergeChannel(ocolor.r, chosen.getRed()),
        mergeChannel(ocolor.g, chosen.getGreen()),
        mergeChannel(ocolor.b, chosen.getBlue()),
        hasAlpha() ? mergeChannel(ocolor.a, chosen.getAlpha()) : ocolor.a);
    }
    if (ocolor.equals(ncolor)) {
      return;
    }
    _property.set(_object, ncolor);
    _button.setBackground(ncolor.getColor(false));
    // keep the other control in step
    if (fromSpinner) {
      if (_chooser != null && _chooser.isShowing()) {
        _chooser.setColor(ncolor.getColor(true));
      }
    } else if (hasAlpha()) {
      _spinner.setValue(ncolor.a);
    }
    fireStateChanged();
  }

  @Override
  public void update ()
  {
    Color4f color = (Color4f)_property.get(_object);
    Color awtColor = color.getColor(false);
    _button.setBackground(awtColor);
    if (hasAlpha()) {
      _spinner.setValue(color.a);
    }
    if (_chooser != null && _chooser.isShowing()) {
      _chooser.setColor(color.getColor(hasAlpha()));
    }
  }

  /**
   * Determines whether the property has an alpha (and so the alpha spinner).
   */
  protected boolean hasAlpha ()
  {
    return _spinner != null;
  }

  /**
   * Returns a channel's value from the chooser's 8-bit one, unless that's just the old value
   * rounded, when the old value is kept exactly.
   */
  protected float mergeChannel (float old, int chosen)
  {
    return (Math.round(old * 255f) == chosen) ? old : chosen / 255f;
  }

  @Override
  protected void didInit ()
  {
    add(new JLabel(getPropertyLabel() + ":"));
    add(_button = new JButton() {
      { // initializer
        // Force the "basic" LookAndFeel for this button so that the background color
        // shows up on all platforms
        setUI(BasicButtonUI.createUI(this));
      }
    });
    _button.setPreferredSize(new Dimension(40, 20));
    _button.addActionListener(this);
    if (getMode().equals("alpha")) {
      add(_spinner = new DraggableSpinner(1f, 0f, 1f, 0.01f));
      _spinner.addChangeListener(this);
    }
  }

  @Override
  protected StringBuilder makeTooltip ()
  {
    return super.makeTooltip()
      .append("<br>A color plus a 0-1 alpha value.");
  }

  /** The button that brings up the color selection dialog. */
  protected JButton _button;

  /** The color chooser. */
  protected JColorChooser _chooser;

  /** The color chooser dialog. */
  protected JDialog _dialog;

  /** The alpha spinner. */
  protected DraggableSpinner _spinner;
}
