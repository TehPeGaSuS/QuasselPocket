/*
 * QuasselPocket - Quassel client for Android
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 */

package de.kuschku.quasseldroid.ui.info.logexport

import androidx.fragment.app.FragmentActivity
import dagger.Binds
import dagger.Module
import dagger.android.ContributesAndroidInjector

@Module
interface LogExportFragmentProvider {
  @Binds
  fun bindFragmentActivity(activity: LogExportActivity): FragmentActivity

  @ContributesAndroidInjector
  fun bindLogExportFragment(): LogExportFragment
}
