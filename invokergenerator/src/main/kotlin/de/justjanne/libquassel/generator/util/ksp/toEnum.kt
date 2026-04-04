/*
 * libquassel
 * Copyright (c) 2024 Janne Mareike Koschinski
 *
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at https://mozilla.org/MPL/2.0/.
 */

package de.justjanne.libquassel.generator.util.ksp

import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.squareup.kotlinpoet.asClassName

internal inline fun <reified T : Enum<T>> KSClassDeclaration.toEnum(): T? {
  val qualifiedName = qualifiedName?.asString() ?: return null
  if (classKind != ClassKind.ENUM_ENTRY) return null
  val enumClassName = T::class.asClassName()
  return T::class.java.enumConstants.find {
    qualifiedName == enumClassName.nestedClass(it.name).canonicalName
  }
}
