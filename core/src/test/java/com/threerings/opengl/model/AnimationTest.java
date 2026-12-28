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

package com.threerings.opengl.model;

import java.util.Random;

import org.junit.Test;

import com.threerings.expr.DynamicScope;
import com.threerings.expr.MutableLong;
import com.threerings.expr.Scope;
import com.threerings.expr.util.ScopeUtil;

import static org.junit.Assert.*;

/**
 * Tests that animations read the time from the clock in their scope, whatever happens to it.
 */
public class AnimationTest
{
  @Test
  public void testClockAdvances ()
  {
    DynamicScope app = createScope("app", 5000L);
    Animation anim = createAnimation(app);
    assertReads(5000L, anim);

    app.get(Scope.NOW, MutableLong.class).value = 5016L;
    assertReads(5016L, anim);
  }

  @Test
  public void testClockChanges ()
  {
    DynamicScope app = createScope("app", 5000L);
    DynamicScope model = new DynamicScope("model", app);
    Animation anim = createAnimation(model);
    assertReads(5000L, anim);

    // replaced
    app.put(Scope.NOW, new MutableLong(6000L));
    assertReads(6000L, anim);

    // hidden by a nearer one, and revealed again
    model.put(Scope.NOW, new MutableLong(7000L));
    assertReads(7000L, anim);
    model.remove(Scope.NOW);
    assertReads(6000L, anim);

    // moved to another parent
    model.setParentScope(createScope("other", 8000L));
    assertReads(8000L, anim);
  }

  @Test
  public void testNoClock ()
  {
    DynamicScope model = new DynamicScope("model");
    Animation anim = createAnimation(model);
    long before = System.currentTimeMillis();
    anim.start();
    long after = System.currentTimeMillis();
    assertTrue(before <= anim._epoch.value && anim._epoch.value <= after);

    // one that turns up later is used, and kept when we're removed from its scope
    DynamicScope app = createScope("app", 5000L);
    model.setParentScope(app);
    assertReads(5000L, anim);
    model.setParentScope(null);
    app.get(Scope.NOW, MutableLong.class).value = 5016L;
    assertReads(5016L, anim);
  }

  @Test
  public void testRandomChanges ()
  {
    Random random = new Random(1); // seeded, so that failures repeat
    DynamicScope[] roots = { createScope("a", 0L), createScope("b", 0L) };
    DynamicScope outer = new DynamicScope("outer", roots[0]);
    DynamicScope inner = new DynamicScope("inner", outer);
    Animation anim = createAnimation(inner);

    for (int ii = 0; ii < 10000; ii++) {
      DynamicScope root = roots[random.nextInt(2)];
      DynamicScope scope = random.nextBoolean() ? outer : inner;
      switch (random.nextInt(6)) {
        case 0: root.put(Scope.NOW, new MutableLong(random.nextInt())); break;
        case 1: scope.put(Scope.NOW, new MutableLong(random.nextInt())); break;
        case 2: scope.remove(Scope.NOW); break;
        case 3: outer.setParentScope(root); break;
        case 4: inner.setParentScope(random.nextBoolean() ? outer : root); break;
        case 5: root.get(Scope.NOW, MutableLong.class).value += 16L; break;
      }
      assertReads(ScopeUtil.resolveTimestamp(anim, Scope.NOW).value, anim);
    }
  }

  /**
   * Asserts that an animation sees the expected time when it ticks and when it starts.
   */
  protected static void assertReads (long expected, Animation anim)
  {
    anim.tick(0f);
    assertEquals(expected, anim._lastTickTimestamp);
    anim.start();
    assertEquals(expected, anim._epoch.value);
  }

  /**
   * Creates an animation that does nothing.
   */
  protected static Animation createAnimation (Scope parent)
  {
    Animation anim = new Animation(null, parent);
    anim._impl = new Animation.Implementation(null, anim) {
      @Override public void start () {
        // the default one needs a config
      }
    };
    return anim;
  }

  /**
   * Creates a scope with a clock.
   */
  protected static DynamicScope createScope (String name, long now)
  {
    DynamicScope scope = new DynamicScope(name);
    scope.put(Scope.NOW, new MutableLong(now));
    return scope;
  }
}
