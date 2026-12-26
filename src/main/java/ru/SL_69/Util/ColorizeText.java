package ru.SL_69.Util;

import org.bukkit.ChatColor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ColorizeText {
    private static final Pattern RGB_PATTERN = Pattern.compile("(?i)&?#([a-f0-9]{6})");

    /** Преобразует legacy-цвета с амперсандом и RGB-коды в строке */
    public String colorizeText(String text) {
        if (text == null) {
            return null;
        }

        Matcher matcher = RGB_PATTERN.matcher(text);
        StringBuilder colored = new StringBuilder();
        while (matcher.find()) {
            StringBuilder replacement = new StringBuilder("§x");
            String hex = matcher.group(1);
            for (char digit : hex.toCharArray()) {
                replacement.append('§').append(digit);
            }
            matcher.appendReplacement(colored, Matcher.quoteReplacement(replacement.toString()));
        }
        matcher.appendTail(colored);

        return ChatColor.translateAlternateColorCodes('&', colored.toString());
    }

    /** Убирает жирный стиль перед выводом в старую консоль, где он отображается подчёркиванием */
    public String removeConsoleBold(String text) {
        return text == null ? null : text.replace(ChatColor.BOLD.toString(), "");
    }
}
