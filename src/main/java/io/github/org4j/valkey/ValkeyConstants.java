package io.github.org4j.valkey;

import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

@UtilityClass
public class ValkeyConstants {

  public static final String PROPERTIES_PREFIX = "org4j.valkey";

  public static final String KEY_FORMAT = "%s:%s:%s";

  public static final String NAME_REGEX = "[a-z0-9]+(-[a-z0-9]+)*";

  static final Pattern NAME = Pattern.compile(NAME_REGEX);

  public static final String LOG_UNAVAILABLE = "Valkey unavailable: {}";

  public static final String UNLOCK_LUA =
      "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end";
  public static final String TAKE_LUA =
      "local value = redis.call('get', KEYS[1]) if value then redis.call('del', KEYS[1]) end return value";
}
