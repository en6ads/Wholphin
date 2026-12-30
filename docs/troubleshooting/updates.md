# Empty Install unknown apps list on Fire OS 7.7.1.6

On Fire TV Cube 3, this bug affects **only Fire OS 7.7.1.6** (`PS7716.5665N`).
Fire OS may block the update and then report that no apps have requested
permission to install other apps. Amazon fixed this in 7.7.1.7.

Connect to the Cube with ADB. Run this command once from a terminal on your
**computer** to grant installation permission only to Wholphin FEL.

```sh
adb shell appops set com.github.damontecres.wholphin.fel REQUEST_INSTALL_PACKAGES allow
```

In Wholphin FEL, go to **Settings → Install update → Download & Update**.
Select **Install** when Fire OS prompts you.

For other versions of Fire OS, follow the [usual update steps](../start/updates.md).
