# <img src="branding/Echoes-64.png" width="40" align="top" alt=""> Echoes

A Fabric mod that adds the echoes from the Unstable SMP. Record yourself or a group of friends, and the recording keeps replaying in your world as an echo.

**[Download on Modrinth](https://modrinth.com/mod/farlands-echoes)**

## Install

You need Minecraft 1.21.11, [Fabric Loader](https://fabricmc.net/use/) and [Fabric API](https://modrinth.com/mod/fabric-api). Drop the jar into your `mods` folder.

On a server, the mod goes on the server. Players should install it too, so that everything looks right.

## Use

1. `/echo record` to start
2. Do something
3. `/echo stop` to save it

To record with friends, make a group first with `/echo group create` and `/echo group invite <player>`. All commands and settings are listed on [Modrinth](https://modrinth.com/mod/farlands-echoes).

## Build it yourself

You need [Java 25](https://adoptium.net/temurin/releases/?version=25).

```
git clone https://github.com/Lumareth/Echoes.git
cd Echoes
./gradlew build
```

On Windows, use `gradlew.bat build` for the last step. The jar ends up in `build/libs/Echoes-1.21.11.jar`.

## Bugs

Found one? [Open an issue](https://github.com/Lumareth/Echoes/issues) and add your log or crash report.

## License

[MIT](LICENSE)
