package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static com.xenoamess.cyan_potion.laevateinn.StudioDrawSubject.*;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawCastTest {
    @Test void everySubjectHasItsOwnNameAndEnglishCaption() {
        var names = new HashSet<String>();
        var captions = new HashSet<String>();
        for (var subject : StudioDrawSubject.values()) {
            String name = StudioDrawCast.name(subject);
            String english = StudioDrawCast.english(subject);
            assertTrue(name.matches("\\p{IsHan}+"), subject.code());
            assertTrue(names.add(name), name);
            assertFalse(english.isBlank(), subject.code());
            assertTrue(captions.add(english), english);
        }
        assertEquals(32, names.size());
    }

    @Test void similarBranchesKeepTheirDistinctPronunciationsAndFullCaptions() {
        assertRole(RA, "阿尔洁布拉", "Rings and Algebras");
        assertRole(QA, "珂婉塔姆", "Quantum Algebra");
        assertRole(AC, "珂缪塔缇芙", "Commutative Algebra");
        assertRole(OA, "欧佩蕾塔", "Operator Algebras");
        assertRole(AT, "阿尔洁布蕾卡", "Algebraic Topology");
        assertRole(GN, "托珀洛姬", "General Topology");
        assertRole(GT, "吉欧托珀娅", "Geometric Topology");
        assertRole(AP, "安娜莉西丝", "Analysis of PDEs");
        assertRole(CA, "克拉茜卡", "Classical Analysis and ODEs");
        assertRole(KT, "凯希欧莉", "K-Theory and Homology");
    }

    private static void assertRole(StudioDrawSubject subject, String name, String english) {
        assertEquals(name, StudioDrawCast.name(subject), subject.code());
        assertEquals(english, StudioDrawCast.english(subject), subject.code());
    }
}
