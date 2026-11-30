# Night Siege (Fabric 1.21.1)

An original 100-day horde challenge, inspired by the public description of Horde Ascension
by RyuzenShinra. It contains none of that mod's code or assets and is not affiliated with it.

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
