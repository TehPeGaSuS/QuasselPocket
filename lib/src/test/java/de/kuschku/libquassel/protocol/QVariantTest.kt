package de.kuschku.libquassel.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class QVariantTest {
  @Test
  fun nullTextIsEmpty() {
    assertEquals("", QVariant.of<String>(null, QtType.QString).valueOrThrow<String>())
    assertEquals("a", QVariant.of("a", QtType.QString).valueOrThrow<String>())
    assertFailsWith<ClassCastException> { QVariant.of<Int>(null, QtType.Int).valueOrThrow<Int>() }
    assertFailsWith<ClassCastException> { QVariant.of<String>(null, QtType.QString).valueOrThrow<Int>() }
  }
}
