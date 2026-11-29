# Night Siege (Fabric 1.21.1)

An original 100-day horde challenge, inspired by the public description of Horde Ascension
by RyuzenShinra. It contains none of that mod's code or assets and is not affiliated with it.

## Build with GitHub (nothing to install except a browser)
1. Create a new GitHub repository.
2. Upload everything in this folder, including the hidden `.github` folder.
   If it does not upload, use "Add file > Create new file", name it
   `.github/workflows/build.yml` and paste the contents in.
3. Open the Actions tab, wait for "build" to finish, and download `nightsiege-jar`.

## Build on your computer
Install JDK 21 and Gradle 8.12, then run `gradle build` in this folder.

## Install
Put `build/libs/nightsiege-fabric-1.21.1-1.0.0.jar` (not the `-sources` jar) in `mods`,
together with Fabric API. Requires Fabric Loader 0.16 or newer.

## Commands
- `/horde status`
- `/horde start <day>` (operator): start that day's wave now
- `/horde stop` (operator): cancel the current wave
- `/horde setday <day>` (operator): jump the campaign to a day

In singleplayer, operator commands need cheats enabled.

## Settings
`config/nightsiege.json` is created on first launch (restart to apply changes).
Waves are in `data/nightsiege/waves.json` and can be overridden with a datapack.

## Notes
- Sleeping is blocked from the warning until the wave is defeated.
- Withers destroy blocks. Test on a copy of your world.
- A horde zombie that drowns into a Drowned counts as defeated.
