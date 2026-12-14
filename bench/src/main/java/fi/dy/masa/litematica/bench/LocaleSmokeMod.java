package fi.dy.masa.litematica.bench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;

import fi.dy.masa.litematica.gui.GuiConfigs;
import fi.dy.masa.litematica.gui.GuiMainMenu;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.util.StringUtils;

/** Checks Vietnamese localization and captures representative Litematica GUIs. */
public final class LocaleSmokeMod implements ClientModInitializer
{
    private static final String TAG = "[LitematicaLocale] ";
    private static final int SCREEN_WAIT_TICKS = 80;
    private final List<String> report = new ArrayList<>();
    private Stage stage = Stage.WAIT_WORLD;
    private int screenTicks;
    private boolean failed;

    @Override
    public void onInitializeClient()
    {
        if (!"locale".equals(System.getProperty("litematica.bench.scenario")))
        {
            return;
        }
        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
    }

    private void onClientTick(Minecraft client)
    {
        if (this.stage == Stage.WAIT_WORLD)
        {
            if (client.level == null && client.screen != null)
            {
                this.selectVietnamese(client);
            }
            return;
        }

        if (this.stage == Stage.WAIT_MAIN_SCREEN || this.stage == Stage.WAIT_CONFIG_SCREEN)
        {
            boolean expectedScreen = this.stage == Stage.WAIT_MAIN_SCREEN
                    ? client.screen instanceof GuiMainMenu
                    : client.screen instanceof GuiConfigs;
            if (!expectedScreen)
            {
                this.screenTicks = 0;
                return;
            }
            if (++this.screenTicks >= SCREEN_WAIT_TICKS)
            {
                this.captureCurrentScreen(client);
            }
        }
    }

    private void selectVietnamese(Minecraft client)
    {
        this.stage = Stage.RELOADING_LANGUAGE;
        client.getLanguageManager().setSelected("vi_vn");
        client.options.languageCode = "vi_vn";
        client.options.save();
        System.out.println(TAG + "LANGUAGE_RELOAD_STARTED selected=vi_vn");

        CompletableFuture<Void> reload = client.reloadResourcePacks();
        reload.whenComplete((ignored, error) -> client.execute(() ->
        {
            if (error != null)
            {
                this.fail(client, "resource reload failed: " + error);
                return;
            }
            if (!"vi_vn".equals(client.getLanguageManager().getSelected()))
            {
                this.fail(client, "selected locale is " + client.getLanguageManager().getSelected());
                return;
            }
            this.verifyTranslations();
            if (this.failed)
            {
                this.finish(client);
                return;
            }
            this.stage = Stage.WAIT_MAIN_SCREEN;
            this.screenTicks = 0;
            GuiBase.openGui(new GuiMainMenu());
            System.out.println(TAG + "MAIN_MENU_OPENED locale=vi_vn");
        }));
    }

    private void verifyTranslations()
    {
        this.checkTranslation("litematica.gui.button.change_menu.configuration_menu", "Configuration menu");
        this.checkTranslation("litematica.gui.title.load_schematic", "Load Schematic");
        this.checkTranslation("litematica.gui.title.configs", "Litematica Configs - General", "General");
        this.checkTranslation("litematica.message.value.on", "ON");
        System.out.println(TAG + "TRANSLATION_CHECKS count=" + this.report.size() + " status=" + (this.failed ? "FAIL" : "PASS"));
    }

    private void checkTranslation(String key, String english, Object... args)
    {
        String malilibValue = StringUtils.translate(key, args);
        String minecraftValue = Component.translatable(key, args).getString();
        boolean valid = !english.equals(malilibValue) && !english.equals(minecraftValue)
                && !key.equals(malilibValue) && !key.equals(minecraftValue);
        String line = key + "\t" + (valid ? "PASS" : "FAIL") + "\tStringUtils=" + clean(malilibValue)
                + "\tComponent=" + clean(minecraftValue);
        this.report.add(line);
        System.out.println(TAG + line);
        this.failed |= !valid;
    }

    private void captureCurrentScreen(Minecraft client)
    {
        boolean mainMenu = this.stage == Stage.WAIT_MAIN_SCREEN;
        String name = mainMenu ? "litematica-locale-main-menu.png" : "litematica-locale-config.png";
        Path screenshot = client.gameDirectory.toPath().resolve("screenshots").resolve(name);
        this.stage = mainMenu ? Stage.CAPTURE_MAIN_SCREEN : Stage.CAPTURE_CONFIG_SCREEN;
        System.out.println(TAG + "SCREENSHOT_REQUESTED name=" + name);
        Screenshot.grab(client.gameDirectory, name, client.getMainRenderTarget(), 1, message -> client.execute(() ->
        {
            boolean exists = Files.isRegularFile(screenshot);
            this.report.add("screenshot\t" + name + "\t" + (exists ? "PASS" : "FAIL"));
            System.out.println(TAG + "SCREENSHOT_SAVED name=" + name + " exists=" + exists + " message=" + message.getString());
            if (!exists)
            {
                this.failed = true;
            }

            if (mainMenu)
            {
                this.stage = Stage.WAIT_CONFIG_SCREEN;
                this.screenTicks = 0;
                GuiBase.openGui(new GuiConfigs());
                System.out.println(TAG + "CONFIG_GUI_OPENED locale=vi_vn");
            }
            else
            {
                this.finish(client);
            }
        }));
    }

    private void finish(Minecraft client)
    {
        Path reportPath = client.gameDirectory.toPath().resolve("litematica-locale-report.tsv");
        try
        {
            Files.writeString(reportPath, String.join("\n", this.report) + "\n", StandardCharsets.UTF_8);
            System.out.println(TAG + "REPORT_SAVED path=" + reportPath);
        }
        catch (IOException error)
        {
            this.failed = true;
            System.out.println(TAG + "REPORT_SAVE_FAILED " + error);
        }
        this.stage = this.failed ? Stage.FAILED : Stage.COMPLETE;
        System.out.println(TAG + "LOCALE_SMOKE_" + (this.failed ? "FAIL" : "PASS"));
        client.execute(client::stop);
    }

    private void fail(Minecraft client, String reason)
    {
        this.failed = true;
        System.out.println(TAG + "FAIL " + reason);
        this.finish(client);
    }

    private static String clean(String value)
    {
        return value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private enum Stage
    {
        WAIT_WORLD,
        RELOADING_LANGUAGE,
        WAIT_MAIN_SCREEN,
        CAPTURE_MAIN_SCREEN,
        WAIT_CONFIG_SCREEN,
        CAPTURE_CONFIG_SCREEN,
        COMPLETE,
        FAILED
    }
}
