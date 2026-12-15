/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.desktop.command

import app.morphe.desktop.command.utility.UtilityCommand
import app.morphe.engine.UpdateChecker
import org.jetbrains.annotations.VisibleForTesting
import picocli.CommandLine.Command
import picocli.CommandLine.IVersionProvider

private object CLIVersionProvider : IVersionProvider {
    override fun getVersion() =
        arrayOf(UpdateChecker.currentVersion()?.let { "AutoMorphe $it" } ?: "AutoMorphe")
}

@Command(
    name = "automorphe",
    description = ["Command line application to use AutoMorphe."],
    mixinStandardHelpOptions = true,
    versionProvider = CLIVersionProvider::class,
    subcommands = [
        PatchCommand::class,
        ListPatchesCommand::class,
        ListCompatibleVersions::class,
        OptionsCommand::class,
        SettingsCommand::class,
        UtilityCommand::class,
    ]
)
@VisibleForTesting
internal object MainCommand
