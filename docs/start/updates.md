# Update Wholphin FEL

Starting with v1.1.2-fel.5, Wholphin FEL checks this fork’s Cube releases,
including prereleases, when the app opens. Open **Settings** to review and
install an update or turn off automatic checks. Fire OS may ask you to allow
Wholphin FEL to install apps. If it returns you to Settings after you grant
permission, select **Download & Update** again. Separate S928X builds use
their own tags. On v1.1.2-fel.4 or earlier, sideload the signed APK once.

If **Install unknown apps** is empty on Fire OS 7.7.1.6, see the
[update workaround](../troubleshooting/updates.md).

## Install a signed update manually

Download the **armeabi-v7a** APK from a [Cube release](https://github.com/signde/Wholphin/releases). Open it on the Cube and install it over the existing public build. This preserves your settings. The installer updates Wholphin FEL independently of stock Wholphin.

If Android reports a signature conflict, check whether you installed a debug build signed with a different key. Back up your settings before uninstalling a conflicting build.

## Update Fire TV AV

The player updater only installs Wholphin FEL. Follow the [Fire TV AV update guide](https://signde.github.io/firetv-passthrough/start/updates/) to update the module separately.
