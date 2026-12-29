package com.darkrockstudios.apps.hammer.common.dependencyinjection

import com.darkrockstudios.apps.hammer.common.data.RefreshExampleProjectUseCase
import com.darkrockstudios.apps.hammer.common.data.migrator.DataMigrator
import com.darkrockstudios.apps.hammer.common.data.migrator.EntryImagePromoter
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration0_1
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration1_2
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration2_3
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration3_4
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration4_5
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration5_6
import com.darkrockstudios.apps.hammer.common.data.migrator.Migration6_7
import org.koin.dsl.module
import org.koin.plugin.module.dsl.factory

val migratorModule = module {
	factory { DataMigrator(get(), get(), get(), get(), lazy { get<RefreshExampleProjectUseCase>() }) }
	factory<RefreshExampleProjectUseCase>()
	factory<Migration0_1>()
	factory<Migration1_2>()
	factory<Migration2_3>()
	factory<Migration3_4>()
	factory<Migration4_5>()
	factory<Migration5_6>()
	factory<Migration6_7>()
	factory<EntryImagePromoter>()
}