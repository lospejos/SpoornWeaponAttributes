# SpoornWeaponAttributes
Weapon Attributes minecraft mod

## Supported Versions

- Minecraft 26.4.1
- Fabric and NeoForge
- Java 25+

## Building

Use the checked-in Gradle wrapper with Java 25:

```sh
./gradlew build
```

The release jars are produced by the platform `shadowJar` tasks:

- `fabric/build/libs/spoornweaponattributes-<version>-fabric.jar`
- `neoforge/build/libs/spoornweaponattributes-<version>-neoforge.jar`

## Testing

```sh
./gradlew :fabric:runClientGameTest
```

Starts a real Minecraft client with an integrated server (needs a display) and checks: attributes are rolled on
inventory tick (weapons and tools only), fire, cold, poison, lightning, crit, lifesteal and explosive change a real
player attack (the explosion does not hurt the player), the anvil rerolls (lapis) and upgrades (diamond), the tooltip
shows the values. The test is in `fabric/src/gametest`; a screenshot goes to
`fabric/build/run/clientGameTest/screenshots/`.
