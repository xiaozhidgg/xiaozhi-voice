package com.xiaozhi.voice.audio.spatial;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 向量计算测试。 */
class Vec3Test {

    private static final double EPS = 1e-9;

    @Test
    void distanceIsEuclidean() {
        Vec3 a = new Vec3(0, 0, 0);
        Vec3 b = new Vec3(3, 4, 0);
        assertEquals(5.0, a.distanceTo(b), EPS);
    }

    @Test
    void distanceIsSymmetric() {
        Vec3 a = new Vec3(1, 2, 3);
        Vec3 b = new Vec3(4, 6, 8);
        assertEquals(a.distanceTo(b), b.distanceTo(a), EPS);
    }

    @Test
    void distanceToSelfIsZero() {
        Vec3 a = new Vec3(7, -3, 2);
        assertEquals(0.0, a.distanceTo(a), EPS);
    }

    @Test
    void lengthUsesPythagoras() {
        assertEquals(5.0, new Vec3(3, 4, 0).length(), EPS);
        assertEquals(13.0, new Vec3(3, 4, 12).length(), EPS);
    }

    @Test
    void subtractWorks() {
        Vec3 r = new Vec3(5, 5, 5).subtract(new Vec3(1, 2, 3));
        assertEquals(4.0, r.x(), EPS);
        assertEquals(3.0, r.y(), EPS);
        assertEquals(2.0, r.z(), EPS);
    }

    @Test
    void addWorks() {
        Vec3 r = new Vec3(1, 2, 3).add(new Vec3(1, 1, 1));
        assertEquals(2.0, r.x(), EPS);
        assertEquals(3.0, r.y(), EPS);
        assertEquals(4.0, r.z(), EPS);
    }

    @Test
    void originIsZero() {
        assertTrue(Vec3.ORIGIN.length() == 0.0);
    }
}
