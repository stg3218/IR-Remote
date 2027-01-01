# IR Remote

An offline Android remote control for phones with an infrared blaster, made with big buttons for worn touchscreens.

<img src="docs/home.png" width="230" alt="First screen"> <img src="docs/finder.png" width="230" alt="Finding a device"> <img src="docs/remote.png" width="230" alt="A custom remote"> <img src="docs/macro.png" width="230" alt="A macro running">

- **Find a device:** pick a type and brand, then step through power codes until it responds, or let the app send them for you.
- **Your own remotes:** mix buttons from different devices, and set the labels, colors, order and room.
- **Macros:** one tap sends several codes in order, with a wait you choose after each.
- **Import:** open `.ir` files or text files of codes, paste Pronto or raw codes, or type a protocol, device and command. Try a code
  and change its frequency before saving it.
- **Backup:** copies your remotes and macros as `.ir` files to a folder a PC can open.
- **Favorites**, volume-key control, and a built-in big-key keyboard.
- **5,394 remotes from 1,426 brands**, including 61 brands of display boards.
- No scrolling, no ads, no internet permission. It can also be the phone's home screen.

## Phones

It has only been tested on one phone: a rooted **LG G2 (Verizon VS980) on stock Android 4.4.2**.

| Phone | How it sends |
|---|---|
| Android reports an IR blaster | Android's own IR API. No root needed. Not tested yet. |
| LG G2 on stock Android 4.4 | LG's driver, run as root, because Android's API doesn't work there. |

### The LG G2 driver isn't included

It's closed LG code that can't be shared here. To build for a G2, put your own copy of the 32-bit `libcir_driver.so` at
`app/src/main/jniLibs/armeabi-v7a/libcir_driver.so`. The app builds and runs without it, but then can't send on that phone.

On a G2 the app runs a small helper as root (`su`). It only loads that driver and sends the codes the app gives it.
See [IrServer.kt](app/src/main/java/app/irremote/root/IrServer.kt).

## Building

You need JDK 17 to 24 and Android SDK platform 36.

```
./gradlew testDebugUnitTest assembleDebug
```

## Code library

| Source | License |
|---|---|
| [Flipper-IRDB](https://github.com/Lucaslhm/Flipper-IRDB), without its `_Converted_` folder | CC0 |
| [SmartIR](https://github.com/smartHomeHub/SmartIR) | MIT, copyright (c) 2019 Vassilis Panos |
| [irdb](https://github.com/probonopd/irdb) | [irdb license](https://github.com/probonopd/irdb/blob/master/LICENSE.md) |

Contains/accesses irdb by Simon Peter and contributors, used under permission. For licensing details and for information
on how to contribute to the database, see https://github.com/probonopd/irdb

**If you reuse this library in your own product, irdb's license applies to you too.** Among other things, you have to tell
the irdb project first by opening an issue there.

The codes were converted with the scripts in [tools](tools). Some irdb codes use signal formats the converter doesn't know
and were left out, and not every converted code has been checked against a real remote.

## License

The app's own code is under the [MIT License](LICENSE). The code library keeps the licenses above; their full texts are in
[licenses.txt](app/src/main/assets/licenses.txt).
