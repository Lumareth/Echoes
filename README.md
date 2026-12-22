# <img src="branding/Echoes-64.png" width="40" align="top" alt=""> Echoes

A Fabric mod that adds the echoes from the Unstable SMP. Record yourself or a group of friends, and the recording keeps replaying in your world as an echo.

**[Download on Modrinth](https://modrinth.com/mod/farlands-echoes)**

## Install

You need Minecraft 26.1 to 26.4.1 (or 1.21.11), [Fabric Loader](https://fabricmc.net/use/) and [Fabric API](https://modrinth.com/mod/fabric-api). Drop the jar into your `mods` folder.

On a server, the mod goes on the server. Players should install it too, so that everything looks right.

## Use

1. `/echo record` to start
2. Do something
3. `/echo stop` to save it

To record with friends, make a group first with `/echo group create` and `/echo group invite <player>`. All commands and settings are listed on [Modrinth](https://modrinth.com/mod/farlands-echoes).

## Build it yourself

You need [Java 25](https://adoptium.net/temurin/releases/?version=25).

```
git clone -b 26.x https://github.com/Lumareth/Echoes.git
cd Echoes
./gradlew build -Pmc=26.4.1
```

Swap `26.4.1` for the Minecraft version you want. On Windows, use `gradlew.bat` instead of `./gradlew`. The jar ends up in `build/libs`.

This branch is for Minecraft 26.x. The 1.21.11 version is on the `main` branch.

## Bugs

Found one? [Open an issue](https://github.com/Lumareth/Echoes/issues) and add your log or crash report.

## License

[MIT](LICENSE)
