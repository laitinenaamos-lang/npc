# RsNpc (source)

Paper 1.21.4 plugin: the Violet Rotation Shop NPC and configurable town NPCs.

## Requirements on the server
- Paper 1.21.4, Java 21
- **Citizens 2.0.37 or newer** (provides the player-model NPCs, skins, looking, sitting and pathfinding)
- **Coins** (the shop pays through Coins' balance manager)
- The server needs internet access so Citizens can fetch skins from Mojang

## Build
    mvn package
The jar is created at `target/RsNpc.jar`. Put it in `plugins/` next to Citizens and Coins.

## Commands (all admin commands need `rsnpc.admin`, default op)
- `/rsnpc spawn` - spawn Violet (skin DarkAuction) on the centre of the block you stand on
- `/rsnpc remove` - remove the nearest Violet / town NPC within 5 blocks
- `/rs` or `/rotationshop` - view the shop (selling only works by right-clicking Violet)
- `/rs setitem <item> <price for 1>`, `/rs removeitem <item>`, `/rs rotate`
- `/spawntownnpc` (alias `/townnpc`) - asks in chat for a name, then a skin (player name)
- `/editnpc <name>` - edit GUI (Sit, Armor/Handhelds, Use Item, Path)
- `/setresttime <seconds>`, `/startpoint`, `/sidepoint`, `/endpoint`, `/pathconfirrm` (alias `/pathconfirm`)

Rotation times follow the `timezone` in `config.yml` (default Europe/Paris, i.e. CET/CEST).
