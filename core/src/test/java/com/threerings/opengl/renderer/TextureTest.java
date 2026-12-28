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

package com.threerings.opengl.renderer;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.IndexColorModel;
import java.awt.image.WritableRaster;

import java.util.Random;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Tests that copying an image's pixels gives the same bytes as drawing it.
 */
public class TextureTest
{
  @Test
  public void testRgb ()
  {
    BufferedImage image = createNoise(BufferedImage.TYPE_3BYTE_BGR);
    assertCopyMatchesDraw(image, true);
    assertCopyMatchesDraw(image, false);
    assertCopyMatchesDraw(image.getSubimage(3, 5, 20, 11), true);
  }

  @Test
  public void testPremultipliedRgba ()
  {
    // every combination of color and alpha
    BufferedImage image = new BufferedImage(256, 256, BufferedImage.TYPE_4BYTE_ABGR);
    WritableRaster raster = image.getRaster();
    for (int alpha = 0; alpha < 256; alpha++) {
      for (int color = 0; color < 256; color++) {
        raster.setPixel(color, alpha, new int[] { color, 255 - color, color ^ 0x55, alpha });
      }
    }
    assertCopyMatchesDraw(image, true);
    assertCopyMatchesDraw(image.getSubimage(3, 5, 20, 11), true);
  }

  @Test
  public void testPalettes ()
  {
    for (int bits : new int[] { 1, 2, 4, 8 }) {
      int size = 1 << bits;
      byte[] r = randomBytes(size), g = randomBytes(size), b = randomBytes(size);
      IndexColorModel[] cmodels = {
        new IndexColorModel(bits, size, r, g, b), // opaque
        new IndexColorModel(bits, size, r, g, b, size / 2), // one transparent color
        new IndexColorModel(bits, size, r, g, b, randomBytes(size)) // translucent
      };
      int type = (bits == 8) ? BufferedImage.TYPE_BYTE_INDEXED : BufferedImage.TYPE_BYTE_BINARY;
      for (IndexColorModel cmodel : cmodels) {
        BufferedImage image = fillWithNoise(new BufferedImage(WIDTH, HEIGHT, type, cmodel));
        assertCopyMatchesDraw(image, true);
        assertCopyMatchesDraw(image, false);
      }
    }
  }

  @Test
  public void testKindsWeMustDraw ()
  {
    // copying would skip the rounding that comes of premultiplying and dividing again
    assertNotCopied(createNoise(BufferedImage.TYPE_4BYTE_ABGR), false);

    assertNotCopied(createNoise(BufferedImage.TYPE_4BYTE_ABGR_PRE), true);
    assertNotCopied(createNoise(BufferedImage.TYPE_INT_ARGB), true);
    assertNotCopied(createNoise(BufferedImage.TYPE_BYTE_GRAY), true);
  }

  /**
   * Asserts that an image can be copied, and that the result is just what we'd get by drawing it.
   */
  protected static void assertCopyMatchesDraw (BufferedImage image, boolean premultiply)
  {
    BufferedImage drawn = createDest(image, premultiply);
    Texture.drawFlipped(image, drawn, false);

    byte[] copied = new byte[getBytes(drawn).length];
    assertTrue("Not copied: " + image, Texture.copyFlipped(image, premultiply, copied));
    assertArrayEquals("premultiply=" + premultiply + ": " + image, getBytes(drawn), copied);
  }

  /**
   * Asserts that we decline to copy an image, and leave the destination alone.
   */
  protected static void assertNotCopied (BufferedImage image, boolean premultiply)
  {
    byte[] dest = getBytes(createDest(image, premultiply));
    assertFalse("Copied: " + image, Texture.copyFlipped(image, premultiply, dest));
    assertArrayEquals(new byte[dest.length], dest);
  }

  protected static BufferedImage createDest (BufferedImage image, boolean premultiply)
  {
    return Texture.createDataImage(image.getColorModel().getNumComponents(), premultiply,
      image.getWidth(), image.getHeight());
  }

  protected static byte[] getBytes (BufferedImage image)
  {
    return ((DataBufferByte)image.getRaster().getDataBuffer()).getData();
  }

  protected static BufferedImage createNoise (int type)
  {
    return fillWithNoise(new BufferedImage(WIDTH, HEIGHT, type));
  }

  /**
   * Fills an image with random samples: for one with a palette, that's random indices.
   */
  protected static BufferedImage fillWithNoise (BufferedImage image)
  {
    WritableRaster raster = image.getRaster();
    for (int yy = 0; yy < image.getHeight(); yy++) {
      for (int xx = 0; xx < image.getWidth(); xx++) {
        for (int bb = 0; bb < raster.getNumBands(); bb++) {
          raster.setSample(xx, yy, bb,
            RANDOM.nextInt(1 << raster.getSampleModel().getSampleSize(bb)));
        }
      }
    }
    return image;
  }

  protected static byte[] randomBytes (int length)
  {
    byte[] bytes = new byte[length];
    RANDOM.nextBytes(bytes);
    return bytes;
  }

  /** The size of our noise images: odd, so that packed pixels don't fill their last byte. */
  protected static final int WIDTH = 61, HEIGHT = 37;

  /** Seeded, so that failures repeat. */
  protected static final Random RANDOM = new Random(1);
}
