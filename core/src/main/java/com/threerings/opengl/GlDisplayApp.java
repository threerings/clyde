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

package com.threerings.opengl;

import java.awt.Dimension;
import java.awt.image.BufferedImage;

import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWImage;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.MemoryUtil;

import com.samskivert.util.RunAnywhere;
import com.samskivert.util.RunQueue;

import com.threerings.opengl.gui.DisplayRoot;
import com.threerings.opengl.gui.Root;
import com.threerings.opengl.util.DisplayMode;
import com.threerings.opengl.util.GlUtil;
import com.threerings.opengl.util.MacContextUpdate;
import com.threerings.opengl.util.MacEventLoop;
import com.threerings.opengl.util.MacFullscreen;

import static com.threerings.opengl.Log.log;

/**
 * A base class for applications that use a GLFW window for display.
 */
public abstract class GlDisplayApp extends GlApp
{
  public GlDisplayApp ()
  {
    _vsync = !Boolean.getBoolean("no_vsync");
  }

  /**
   * Returns the GLFW window handle.
   */
  public long getWindow ()
  {
    return _window;
  }

  /**
   * Returns the current window width in pixels (framebuffer size).
   */
  public int getWindowWidth ()
  {
    return _fbWidth;
  }

  /**
   * Returns the current window height in pixels (framebuffer size).
   */
  public int getWindowHeight ()
  {
    return _fbHeight;
  }

  /**
   * Returns whether the window is currently fullscreen.
   */
  public boolean isFullscreen ()
  {
    return _window != MemoryUtil.NULL &&
      GLFW.glfwGetWindowMonitor(_window) != MemoryUtil.NULL;
  }

  /**
   * Returns whether the window is currently active (focused).
   */
  public boolean isActive ()
  {
    return _window != MemoryUtil.NULL &&
      GLFW.glfwGetWindowAttrib(_window, GLFW.GLFW_FOCUSED) != 0;
  }

  /**
   * Returns whether the display/window has been created.
   */
  public boolean isCreated ()
  {
    return _window != MemoryUtil.NULL;
  }

  /**
   * Returns whether the window was resized since the last call.
   */
  public boolean wasResized ()
  {
    boolean resized = _wasResized;
    _wasResized = false;
    return resized;
  }

  /**
   * Sets whether the window is resizable.
   */
  public void setResizable (boolean resizable)
  {
    _resizable = resizable;
    if (_window != MemoryUtil.NULL) {
      GLFW.glfwSetWindowAttrib(_window, GLFW.GLFW_RESIZABLE,
        resizable ? GLFW.GLFW_TRUE : GLFW.GLFW_FALSE);
    }
  }

  /**
   * Positions and sizes the (undecorated) window to cover its monitor's full video mode, producing
   * a borderless fullscreen window.
   *
   * TODO: on multi-monitor setups, fill the monitor under the window's center rather than always
   * the primary.
   */
  protected void fillMonitorBorderless ()
  {
    long monitor = GLFW.glfwGetPrimaryMonitor();
    if (monitor == MemoryUtil.NULL) {
      return;
    }
    int[] mx = { 0 }, my = { 0 };
    GLFW.glfwGetMonitorPos(monitor, mx, my);
    GLFWVidMode vidMode = GLFW.glfwGetVideoMode(monitor);
    if (vidMode == null) {
      return;
    }
    GLFW.glfwSetWindowMonitor(_window, MemoryUtil.NULL, mx[0], my[0],
      vidMode.width(), vidMode.height(), GLFW.GLFW_DONT_CARE);
  }

  /**
   * Sets the window title.
   */
  public void setTitle (String title)
  {
    _title = title;
    if (_window != MemoryUtil.NULL) {
      GLFW.glfwSetWindowTitle(_window, title);
    }
  }

  /**
   * Sets whether vsync is enabled.
   */
  public void setVSyncEnabled (boolean enabled)
  {
    _vsync = enabled;
    if (_window != MemoryUtil.NULL) {
      GLFW.glfwMakeContextCurrent(_window);
      GLFW.glfwSwapInterval(enabled ? 1 : 0);
    }
  }

  /**
   * Re-applies the cursor input mode appropriate for the current display state: captured in
   * fullscreen (so it can't wander onto other monitors) except on macOS, normal otherwise.
   * GLFW releases {@code GLFW_CURSOR_CAPTURED} on focus loss and the reapply-on-regain is unreliable
   * around iconify/restore (alt-tab) and momentary focus thefts, so callers (notably the
   * focus callback in {@link com.threerings.opengl.gui.DisplayRoot}) invoke this on focus
   * regain to put the cursor back under control.
   */
  public void refreshCursorMode ()
  {
    if (_window != MemoryUtil.NULL) {
      // GLFW's Cocoa backend doesn't implement CAPTURED: it hides the cursor without confining
      // it. TODO: confine natively on macOS if second-monitor wandering is reported there.
      boolean capture = isFullscreen() && !RunAnywhere.isMacOS();
      GLFW.glfwSetInputMode(_window, GLFW.GLFW_CURSOR,
        capture ? GLFW.GLFW_CURSOR_CAPTURED : GLFW.GLFW_CURSOR_NORMAL);
    }
  }

  /**
   * Synchronizes the frame rate to the given FPS. Call once per frame; zero and negative values
   * are no-ops.
   *
   * <p>Each frame is timed from when the last one was <em>due</em>, not from when we woke up:
   * {@link Thread#sleep} always overshoots a little, and timing from the wakeup would add that to
   * every frame. A frame that runs late shortens the wait for the next one, by up to one frame.
   */
  public void sync (int fps)
  {
    if (fps <= 0) return;
    long targetNanos = 1_000_000_000L / fps;
    long due = _lastFrameTime + targetNanos;
    long sleepNanos = due - System.nanoTime();
    if (sleepNanos > 0) {
      try {
        Thread.sleep(sleepNanos / 1_000_000, (int)(sleepNanos % 1_000_000));
      } catch (InterruptedException e) {
        // ignore
      }
    }
    // if we're over a frame late, drop the frames we missed rather than racing to catch up
    long now = System.nanoTime();
    _lastFrameTime = (now - due > targetNanos) ? now - targetNanos : due;
  }

  protected void initSharedManagers ()
  {
    _mainQueue = new ConcurrentLinkedQueue<>();
    _mainRunQueue = new RunQueue() {
      @Override public void postRunnable (Runnable r) {
        _mainQueue.add(r);
      }
      @Override public boolean isDispatchThread () {
        return Thread.currentThread() == _mainThread;
      }
      @Override public boolean isRunning () {
        // Always return true: the queue can always accept tasks (they'll be
        // processed once mainLoop starts). Returning false even once causes
        // samskivert Interval to permanently cancel itself.
        return true;
      }
    };

    super.initSharedManagers();
  }

  /**
   * Ensures GLFW is initialized (safe to call multiple times).
   */
  protected void ensureGlfwInit ()
  {
    if (_glfwInited) return;
    // On macOS, use the async GLFW build that allows AWT/Swing to coexist
    // with GLFW. This avoids glfwPollEvents hanging when AWT is initialized.
    if (RunAnywhere.isMacOS()) {
      java.awt.Toolkit.getDefaultToolkit(); // tickle the awt prior to init
      Configuration.GLFW_LIBRARY_NAME.set("glfw_async");
    }
    // On macOS, tell GLFW not to change the working directory to the
    // .app bundle Resources dir (we manage resources ourselves).
    GLFW.glfwInitHint(GLFW.GLFW_COCOA_CHDIR_RESOURCES, GLFW.GLFW_FALSE);
    // On Linux, pin GLFW to X11 (via XWayland on Wayland sessions). The Steam Overlay's
    // gameoverlayrenderer.so only hooks GLX; it has no Wayland hook, so a Wayland-native
    // GLFW window has no overlay. Matches LWJGL 2's X11-only behavior.
    if (RunAnywhere.isLinux()) {
      GLFW.glfwInitHint(GLFW.GLFW_PLATFORM, GLFW.GLFW_PLATFORM_X11);
    }
    if (!GLFW.glfwInit()) {
      log.warning("Failed to initialize GLFW.");
      return;
    }
    _glfwInited = true;
    GLFW.glfwPollEvents();
  }

  @Override
  public float getPixelScaleFactor ()
  {
    if (_scale > 0) return _scale;
    ensureGlfwInit();
    long monitor = GLFW.glfwGetPrimaryMonitor();
    if (monitor == MemoryUtil.NULL) return 1f;
    float[] sx = new float[1], sy = new float[1];
    GLFW.glfwGetMonitorContentScale(monitor, sx, sy);
    return _scale = sx[0];
  }

  @Override
  public float getWindowScaleFactor ()
  {
    if (_window != MemoryUtil.NULL) {
      int[] fw = { 0 }, ww = { 0 };
      GLFW.glfwGetFramebufferSize(_window, fw, null);
      GLFW.glfwGetWindowSize(_window, ww, null);
      if (ww[0] > 0) return (float)fw[0] / ww[0];
    }
    return getPixelScaleFactor();
  }

  /**
   * Gets the desktop display mode via GLFW.
   * Dimensions are in pixels (physical resolution).
   */
  public DisplayMode getDesktopDisplayMode ()
  {
    ensureGlfwInit();
    long monitor = GLFW.glfwGetPrimaryMonitor();
    if (monitor != MemoryUtil.NULL) {
      GLFWVidMode vidMode = GLFW.glfwGetVideoMode(monitor);
      if (vidMode != null) {
        float scale = getWindowScaleFactor();
        return new DisplayMode(Math.round(vidMode.width() * scale),
          Math.round(vidMode.height() * scale), vidMode.refreshRate());
      }
    }
    return new DisplayMode(1024, 768, 60); // make something up... ouch!
  }

  public DisplayMode getCurrentDisplayMode ()
  {
    if (isFullscreen()) return getDesktopDisplayMode();
    if (_borderless) return getDesktopDisplayMode().asBorderless();
    var mode = new DisplayMode(getWindowWidth(), getWindowHeight());
    return MacFullscreen.isFullscreen(_window) ? mode.asMaxed() : mode;
  }

  /**
   * Gets all available display modes.
   * Dimensions are in pixels (physical resolution).
   */
  public DisplayMode[] getAvailableDisplayModes ()
  {
    ensureGlfwInit();
    long monitor = GLFW.glfwGetPrimaryMonitor();
    if (monitor == MemoryUtil.NULL) return new DisplayMode[0];
    GLFWVidMode.Buffer vidModes = GLFW.glfwGetVideoModes(monitor);
    if (vidModes == null) return new DisplayMode[0];
    DisplayMode[] modes = new DisplayMode[vidModes.limit()];
    for (int ii = 0; ii < vidModes.limit(); ii++) {
      vidModes.position(ii);
      modes[ii] = new DisplayMode(vidModes.width(), vidModes.height(), vidModes.refreshRate());
    }
    return modes;
  }

  /**
   * Sets the display mode.
   */
  public void setDisplayMode (DisplayMode mode)
  {
    setDisplayMode(mode, null);
  }

  public void setDisplayMode (DisplayMode mode, Runnable onComplete)
  {
    setDisplayMode(mode, onComplete, null);
  }

  private void setDisplayMode (DisplayMode mode, Runnable onComplete, Boolean wasFsOverride)
  {
    if (_window == MemoryUtil.NULL) {
      _pendingMode = mode;
      if (onComplete != null) {
        log.warning("Running startup onComplete too soon... TODO");
        onComplete.run();
      }
      return;
    }
    boolean wasFullscreen = GLFW.glfwGetWindowMonitor(_window) != MemoryUtil.NULL;
    // 1. Exit fullscreen, if needed, first and foremost
    if (wasFullscreen && !mode.isFullscreen()) {
      GLFW.glfwSetWindowMonitor(_window, MemoryUtil.NULL, 0, 0,
        100, 100, GLFW.GLFW_DONT_CARE);
      GLFW.glfwPollEvents();
      postRunnable(() -> setDisplayMode(mode, onComplete, wasFullscreen));
      return;
    }

    // 2. If going in or out of Mac "Spaces" mode (green button), do that next and wait to complete.
    if (mode.isMaxed() != MacFullscreen.isFullscreen(_window)) {
      MacFullscreen.setFullscreen(_window, mode.isMaxed(), getRunQueue(),
          () -> setDisplayMode(mode, onComplete, wasFullscreen)); // re-enter
      return;
    }

    // Past the async transitions: apply the window decoration for the target mode (borderless is
    // undecorated). Fullscreen ignores decoration, so this is a harmless no-op there.
    _borderless = mode.isBorderless();
    GLFW.glfwSetWindowAttrib(_window, GLFW.GLFW_DECORATED,
      _borderless ? GLFW.GLFW_FALSE : GLFW.GLFW_TRUE);

    // 3. If going to fullscreen, do that
    if (mode.isFullscreen()) {
      // Fullscreen: pixel dimensions match monitor video mode directly
      long monitor = GLFW.glfwGetPrimaryMonitor();
      GLFW.glfwSetWindowMonitor(_window, monitor, 0, 0,
        mode.width, mode.height,
        mode.frequency > 0 ? mode.frequency : GLFW.GLFW_DONT_CARE);

    // 3b. Borderless: an undecorated window filling the monitor (a "fake fullscreen").
    } else if (mode.isBorderless()) {
      fillMonitorBorderless();

    // 4. If the new mode is windowed
    } else if (mode.isWindowed()) {
      // Windowed: glfwSetWindowMonitor's size args are screen coords, so we divide pixel
      // dims by the fb/win ratio of the target (windowed) state.
      //
      // We use the live window's fb/win ratio (getWindowScaleFactor), NOT the monitor's
      // content scale (getPixelScaleFactor). They differ meaningfully on two platforms:
      //   - Windows DPI-aware (our default): window coordinates ARE pixels, so fb/win is 1
      //     regardless of the OS's display scaling. Monitor content scale reports e.g. 2
      //     at 200% scaling, which would make us halve the requested size.
      //   - macOS when fullscreen at a non-native video mode: fb/win is momentarily 1 even
      //     on Retina. We handle that by exiting fullscreen first (below), which lets the
      //     window report its actual post-transition ratio before we query.
      float scale = getWindowScaleFactor();
      int winW = Math.round(mode.width / scale);
      int winH = Math.round(mode.height / scale);

      // Where to position the window: if we're resizing a windowed window, keep its
      // current top-left. If we're coming out of fullscreen, center on the primary monitor.
      int xpos, ypos;
      if (wasFullscreen || (wasFsOverride != null && wasFsOverride.booleanValue())) {
        int[] wx = { 0 }, wy = { 0 }, ww = { 0 }, wh = { 0 };
        GLFW.glfwGetMonitorWorkarea(GLFW.glfwGetPrimaryMonitor(), wx, wy, ww, wh);
        xpos = wx[0] + (ww[0] - winW) / 2;
        ypos = wy[0] + (wh[0] - winH) / 2;
      } else {
        int[] x = { 0 }, y = { 0 };
        GLFW.glfwGetWindowPos(_window, x, y);
        xpos = x[0];
        ypos = y[0];
      }
      GLFW.glfwSetWindowMonitor(_window, MemoryUtil.NULL,
        Math.max(0, xpos), Math.max(0, ypos), winW, winH, GLFW.GLFW_DONT_CARE);
    }
    refreshCursorMode();
    GLFW.glfwSwapInterval(_vsync ? 1 : 0);
    updateRendererSize();
    if (onComplete != null) onComplete.run();
  }

  /**
   * Returns the OpenGL adapter/renderer string (replaces Display.getAdapter()).
   */
  public String getAdapter ()
  {
    return org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER);
  }

  /**
   * Sets the display icon. GLFW will pick the best-matching size for the window manager,
   * so it's fine to pass multiple sizes of the same icon. On macOS this is a no-op at the
   * GLFW level — icons come from the .app bundle.
   *
   * @param paths the resource paths of the icons to set.
   */
  public void setIcon (String... paths)
  {
    final boolean DEBUG = true;
    if (RunAnywhere.isMacOS() && !DEBUG) return;
    if (_window == MemoryUtil.NULL) {
      _pendingIconPaths = paths;
      return;
    }
    applyIcons(paths);
  }

  /**
   * Loads icons from the given resource paths and hands them to GLFW.
   */
  protected void applyIcons (String[] paths)
  {
    if (paths == null || paths.length == 0) return;
    BufferedImage[] images = new BufferedImage[paths.length];
    int loaded = 0;
    for (int ii = 0; ii < paths.length; ii++) {
      try {
        images[loaded] = getResourceManager().getImageResource(paths[ii]);
        loaded++;
      } catch (Exception e) {
        log.warning("Failed to load icon.", "path", paths[ii], e);
      }
    }
    if (loaded == 0) return;

    GLFWImage.Buffer buf = GLFWImage.malloc(loaded);
    // buf.pixels(pb) stores the buffer's native address in the struct — the Java wrapper must
    // remain strongly reachable until glfwSetWindowIcon copies the data, or GC could free the
    // direct-buffer backing memory mid-call. This array is that anchor.
    ByteBuffer[] keepalive = new ByteBuffer[loaded];
    try {
      for (int ii = 0; ii < loaded; ii++) {
        ByteBuffer pb = GlUtil.getRgbaPixels(images[ii]);
        keepalive[ii] = pb;
        buf.position(ii).width(images[ii].getWidth()).height(images[ii].getHeight()).pixels(pb);
      }
      buf.position(0);
      GLFW.glfwSetWindowIcon(_window, buf);
    } finally {
      buf.free();
    }
  }

  // documentation inherited from interface GlContext
  public void makeCurrent ()
  {
    GLFW.glfwMakeContextCurrent(_window);
  }

  @Override
  public RunQueue getRunQueue ()
  {
    return _mainRunQueue;
  }

  @Override
  public Root createRoot ()
  {
    if (_displayRoot == null) {
      _displayRoot = new DisplayRoot(this);
    }
    return _displayRoot;
  }

  @Override
  public void startup ()
  {
    // This thread becomes the game main/GL thread, running the GLFW loop. On macOS it is
    // NOT the AppKit main thread: AWT owns that, and the glfw_async build marshals Cocoa
    // calls to it (see MacFullscreen).
    _mainThread = Thread.currentThread();
    _running = true;
    init();
    if (_window == MemoryUtil.NULL) {
      _running = false;
      return;
    }
    GLFW.glfwPostEmptyEvent();
    mainLoop(); // holds this thread!
    performShutdown();
  }

  @Override
  public void shutdown ()
  {
    _running = false;
  }

  /**
   * Performs the actual shutdown cleanup. Called from the main loop thread.
   */
  protected void performShutdown ()
  {
    willShutdown();
    if (_window != MemoryUtil.NULL) {
      GLFW.glfwDestroyWindow(_window);
      _window = MemoryUtil.NULL;
      _scale = 0;
    }
    GLFW.glfwTerminate();
    System.exit(_exitStatus);
  }

  @Override
  protected void init ()
  {
    if (!createDisplay()) {
      log.warning("Failed to create display.");
      return;
    }
    super.init();
  }

  @Override
  protected void didInit ()
  {
    // Nothing to do here — the main loop is started by startup() after init().
  }

  /**
   * The main render/event loop. Runs on the game main thread (on macOS, distinct from
   * the AppKit main thread).
   */
  protected void mainLoop ()
  {
    // Pump events before showing the window so macOS NSApplication is ready,
    // then show the window. Showing before the first poll blocks on macOS.
    GLFW.glfwPollEvents();
    GLFW.glfwShowWindow(_window);

    boolean pollEvents = shouldPollEvents();
    while (_running) {
      if (GLFW.glfwWindowShouldClose(_window)) {
        _running = false;
        break;
      }

      if (pollEvents) GLFW.glfwPollEvents();

      // Process any queued tasks
      Runnable task;
      while ((task = _mainQueue.poll()) != null) {
        try {
          task.run();
        } catch (Exception e) {
          log.warning("Error in queued task.", e);
        }
      }

      // Apply any context update deferred from the AppKit thread (see MacContextUpdate);
      // safe here because no frame is being encoded.
      MacContextUpdate.processPending();

      updateFrame();
    }
  }

  /**
   * Returns whether {@link #mainLoop} should pump window events with {@code glfwPollEvents}.
   *
   * <p>Not when AWT already runs AppKit's event loop (macOS): glfw_async runs each poll as a
   * second event pump nested inside AWT's, which on macOS 27 defeats AppKit's own tracking of
   * window-frame drags and clicks (edge resize, the close button). AWT's loop already delivers
   * every event to our window, so the poll adds nothing there.
   */
  protected boolean shouldPollEvents ()
  {
    return !MacEventLoop.isRunning();
  }

  @Override
  protected void willShutdown ()
  {
    if (_displayRoot != null) {
      _displayRoot.dispose();
      _displayRoot = null;
    }
    super.willShutdown();
  }

  @Override
  protected void initRenderer ()
  {
    int[] w = new int[1], h = new int[1];
    GLFW.glfwGetFramebufferSize(_window, w, h);
    _fbWidth = w[0];
    _fbHeight = h[0];
    _renderer.init(_fbWidth, _fbHeight);
  }

  /**
   * Update the renderer size after a mode change.
   */
  protected void updateRendererSize ()
  {
    if (_window != MemoryUtil.NULL) {
      _renderer.setSize(_fbWidth, _fbHeight);
    }
  }

  /**
   * Return the size to use for rendering.
   */
  protected Dimension calcRendererSize ()
  {
    return new Dimension(_fbWidth, _fbHeight);
  }

  /**
   * Creates the GLFW window with one of the supported pixel formats.
   *
   * @return true if successful.
   */
  protected boolean createDisplay ()
  {
    ensureGlfwInit();
    if (!_glfwInited) return false;

    GLFW.glfwDefaultWindowHints();
    GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
    GLFW.glfwWindowHint(GLFW.GLFW_RESIZABLE, _resizable ? GLFW.GLFW_TRUE : GLFW.GLFW_FALSE);
    // Borderless: derive from the pending mode; create the window with no OS decoration (title
    // bar / frame), then size it to fill the monitor after creation, below.
    _borderless = _pendingMode != null && _pendingMode.isBorderless();
    GLFW.glfwWindowHint(GLFW.GLFW_DECORATED, _borderless ? GLFW.GLFW_FALSE : GLFW.GLFW_TRUE);
    // Force GLX (not EGL) context creation on Linux: Steam Overlay's hooks live in GLX.
    // GLFW's default is "native" which is GLX on X11, but pinning it is cheap insurance
    // against future default changes.
    GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_CREATION_API, GLFW.GLFW_NATIVE_CONTEXT_API);
    // Leave GLFW_AUTO_ICONIFY at its default (true for fullscreen) so alt-tab works: the
    // fullscreen window iconifies on focus loss so the user can reach other apps. The
    // two-monitor wandering case is handled by GLFW_CURSOR_CAPTURED, applied here and
    // re-applied on focus regain via DisplayRoot's focus callback.
    // MSAA sample count (0 disables multisampling). The driver picks the closest supported
    // value if it can't honor the exact request. Must be set before glfwCreateWindow.
    GLFW.glfwWindowHint(GLFW.GLFW_SAMPLES, getAntialiasingLevel());

    // _pendingMode dimensions are in pixels. For fullscreen, glfwCreateWindow wants pixel
    // dimensions matching a monitor video mode, with a non-null monitor handle. For
    // windowed, it wants "screen coordinates" — which on macOS are logical points (so we
    // divide pixel dims by the monitor content scale), but on Windows (DPI-aware) and on
    // Linux/X11 are just pixels (divide by 1). We have no live window yet to query a
    // real fb/win ratio, so we pick the divisor by platform.
    // Borderless overrides a saved (exclusive) fullscreen mode: we create a windowed window and
    // fill the monitor below, giving a borderless "fake fullscreen" regardless of the saved pref.
    boolean fs = !_borderless && _pendingMode != null && _pendingMode.isFullscreen();
    long monitor = fs ? GLFW.glfwGetPrimaryMonitor() : MemoryUtil.NULL;
    int initWidth, initHeight;
    if (_pendingMode != null && fs) {
      initWidth = _pendingMode.width;
      initHeight = _pendingMode.height;
      if (_pendingMode.frequency > 0) {
        GLFW.glfwWindowHint(GLFW.GLFW_REFRESH_RATE, _pendingMode.frequency);
      }
    } else if (_pendingMode != null) {
      float winScale = RunAnywhere.isMacOS() ? getPixelScaleFactor() : 1f;
      initWidth = Math.round(_pendingMode.width / winScale);
      initHeight = Math.round(_pendingMode.height / winScale);
    } else {
      // safeish default
      initWidth = 1024;
      initHeight = 768;
    }
    _window = GLFW.glfwCreateWindow(initWidth, initHeight,
      _title != null ? _title : "Clyde", monitor, MemoryUtil.NULL);
    _scale = 0;
    if (_window == MemoryUtil.NULL) {
      log.warning("Couldn't create window!");
      return false;
    }
    // Borderless: size/position the undecorated window to fill its monitor. Skip when going to
    // real (exclusive) fullscreen, which covers the monitor already.
    if (_borderless && !fs) {
      fillMonitorBorderless();
    }
    if (!_borderless && _pendingMode != null && _pendingMode.isMaxed()) {
      MacFullscreen.setFullscreen(_window, true, getRunQueue(), null /*onComplete*/);
    }
    refreshCursorMode();
    _pendingMode = null;
    GLFW.glfwMakeContextCurrent(_window);
    GL.createCapabilities();
    // macOS: reroute AppKit-thread NSOpenGLContext updates into our frame loop.
    MacContextUpdate.install(_window);
    GLFW.glfwSwapInterval(_vsync ? 1 : 0);
    GLFW.glfwSetFramebufferSizeCallback(_window, (win, w, h) -> {
      _fbWidth = w;
      _fbHeight = h;
      _wasResized = true;
    });
    if (_pendingIconPaths != null) {
      applyIcons(_pendingIconPaths);
      _pendingIconPaths = null;
    }
    GLFW.glfwPollEvents();
    return true;
  }

  /**
   * Updates and renders a single frame.
   */
  protected void updateFrame ()
  {
    try {
      // Events were pumped (see shouldPollEvents) at the top of the main loop, before tasks.
      updateView();
      // Check if window is visible/not iconified
      if (GLFW.glfwGetWindowAttrib(_window, GLFW.GLFW_VISIBLE) != 0) {
        renderView();
      }
      GLFW.glfwSwapBuffers(_window);

    } catch (Exception e) {
      log.warning("Caught exception in frame loop.", e);
    }
  }


  /** Whether GLFW has been initialized. */
  protected boolean _glfwInited;

  /** The GLFW window handle. */
  protected long _window = MemoryUtil.NULL;

  /** Our cached screen scale, probably 1 or 2, or 0 if not yet set. */
  protected float _scale;

  /** The window title (stored so it can be set before window creation). */
  protected String _title;

  /** Display mode requested before window creation (applied at create time). */
  protected DisplayMode _pendingMode;

  /** Icon paths requested before window creation (applied at create time). */
  protected String[] _pendingIconPaths;

  /** Whether vsync is enabled. */
  protected boolean _vsync;

  /** Whether the window should be resizable. */
  protected boolean _resizable = true;

  /** Whether the window is borderless: undecorated and filling its monitor. */
  protected boolean _borderless;

  /** Whether the window was resized. */
  protected volatile boolean _wasResized;

  /** Cached framebuffer dimensions, updated from the framebuffer size callback. */
  protected volatile int _fbWidth, _fbHeight;

  /** Whether the main loop is running. */
  protected volatile boolean _running;

  /** When the last frame was due, for sync(). */
  protected long _lastFrameTime = System.nanoTime();

  /** Our root. */
  protected Root _displayRoot;

  /** Queue of tasks to run on the main/GL thread. */
  protected ConcurrentLinkedQueue<Runnable> _mainQueue;

  /** A RunQueue that posts to the main/GL thread. */
  protected RunQueue _mainRunQueue;

  /** The main thread reference for RunQueue.isDispatchThread(). */
  protected Thread _mainThread = Thread.currentThread();
}
