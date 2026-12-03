package eu.avalanche7.paradigm.modules.economy;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import eu.avalanche7.paradigm.platform.Interfaces.IConfig;
import eu.avalanche7.paradigm.utils.AtomicFileIO;

record EconomyConfig(boolean enabled, Currency currency, long startingBalance, long maximumBalance,
                     boolean paymentsEnabled, boolean allowOfflinePayments, long minimumPayment,
                     boolean leaderboardEnabled, int leaderboardPageSize, int historyPageSize) {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Pattern DECIMAL = Pattern.compile("[+-]?[0-9]+(?:\\.[0-9]+)?");

    static EconomyConfig load(IConfig platform) throws IOException {
        var path = platform.resolveConfigPath("paradigm/economy.json");
        if (Files.notExists(path)) AtomicFileIO.writeUtf8Atomic(path, writer -> GSON.toJson(new FileConfig(), writer));
        try (var reader = Files.newBufferedReader(path)) {
            var raw = GSON.fromJson(reader, FileConfig.class);
            if (raw == null) throw new IllegalArgumentException("Expected an economy configuration object");
            return raw.validate();
        }
    }

    static BigDecimal parseCommandAmount(String input) {
        if (input == null || input.length() > 32 || !DECIMAL.matcher(input).matches()) {
            throw new IllegalArgumentException("Invalid decimal amount");
        }
        return new BigDecimal(input);
    }

    long units(BigDecimal amount) {
        return currency.units(amount);
    }

    record Currency(String nameSingular, String namePlural, String symbol, String format, int decimalPlaces) {
        private static final Pattern TOKEN = Pattern.compile("\\{(symbol|amount|name)\\}");

        Currency {
            if (decimalPlaces < 0 || decimalPlaces > 9 || !validText(nameSingular, 40, false)
                    || !validText(namePlural, 40, false) || !validText(symbol, 12, true)
                    || !validText(format, 80, false) || !format.contains("{amount}")) {
                throw new IllegalArgumentException("Invalid economy currency or format");
            }
            if (TOKEN.matcher(format).replaceAll("").matches("(?s).*[{}].*")) {
                throw new IllegalArgumentException("Unknown economy format placeholder");
            }
        }

        private static boolean validText(String text, int limit, boolean allowEmpty) {
            return text != null && (allowEmpty || !text.isBlank()) && text.length() <= limit
                    && text.codePoints().noneMatch(Character::isISOControl);
        }

        long units(BigDecimal amount) {
            if (amount == null || amount.signum() < 0 || amount.scale() > decimalPlaces
                    || (long) amount.precision() - amount.scale() + decimalPlaces > 19) {
                throw new IllegalArgumentException("Amount is negative or outside the supported range or precision");
            }
            return amount.movePointRight(decimalPlaces).longValueExact();
        }

        BigDecimal decimal(long units) { return BigDecimal.valueOf(units, decimalPlaces); }

        String display(long units) {
            BigDecimal amount = decimal(units);
            String name = amount.abs().compareTo(BigDecimal.ONE) == 0 ? nameSingular : namePlural;
            return TOKEN.matcher(format).replaceAll(match -> Matcher.quoteReplacement(switch (match.group(1)) {
                case "symbol" -> symbol;
                case "name" -> name;
                default -> amount.toPlainString();
            }));
        }
    }

    private static final class FileConfig {
        boolean enabled;
        CurrencySettings currency = new CurrencySettings();
        BigDecimal startingBalance = BigDecimal.ZERO;
        BigDecimal maximumBalance = new BigDecimal("1000000000");
        Payments payments = new Payments();
        Leaderboard leaderboard = new Leaderboard();
        History transactions = new History();

        EconomyConfig validate() {
            if (currency == null || payments == null || leaderboard == null || transactions == null) {
                throw new IllegalArgumentException("Missing economy configuration section");
            }
            var validatedCurrency = new Currency(currency.nameSingular, currency.namePlural,
                    currency.symbol, currency.format, currency.decimalPlaces);
            long start = validatedCurrency.units(startingBalance);
            long maximum = validatedCurrency.units(maximumBalance);
            long minimum = payments.minimumAmount == null ? 1 : validatedCurrency.units(payments.minimumAmount);
            if (maximum < 1 || start > maximum || minimum < 1 || minimum > maximum) {
                throw new IllegalArgumentException("Invalid economy starting balance, maximum balance or minimum payment");
            }
            return new EconomyConfig(enabled, validatedCurrency, start, maximum, payments.enabled, payments.allowOfflinePlayers,
                    minimum, leaderboard.enabled, pageSize(leaderboard.pageSize), pageSize(transactions.pageSize));
        }

        private static int pageSize(int size) {
            if (size < 1 || size > 100) throw new IllegalArgumentException("Economy pageSize must be between 1 and 100");
            return size;
        }
    }

    // Some supported Minecraft versions ship Gson without record adapters.
    private static final class CurrencySettings {
        String nameSingular = "Dollar";
        String namePlural = "Dollars";
        String symbol = "$";
        String format = "{symbol}{amount}";
        int decimalPlaces = 2;
    }

    private static final class Payments {
        boolean enabled = true;
        boolean allowOfflinePlayers = true;
        BigDecimal minimumAmount;
    }

    private static final class Leaderboard {
        boolean enabled = true;
        int pageSize = 10;
    }

    private static final class History {
        int pageSize = 10;
    }
}
