package io.github.org4j.valkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.org4j.error.exception.GeneralException;
import java.time.Duration;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ValkeyKeysIT {

  @Container
  static final GenericContainer<?> VALKEY =
      new GenericContainer<>(ResourceBundle.getBundle("images").getString("valkey"))
          .withCommand(
              "valkey-server",
              "--user",
              "default",
              "off",
              "--user",
              "customer-gw",
              "on",
              ">valkey-it",
              "resetkeys",
              "~customer-gw:*",
              "resetchannels",
              "-@all",
              "+get",
              "+set",
              "+del",
              "+incr",
              "+expire",
              "+ttl",
              "+eval",
              "+evalsha",
              "+ping",
              "+info",
              "+hello",
              "+client|setinfo",
              "--user",
              "it-admin",
              "on",
              ">admin-it",
              "~*",
              "+@all")
          .withExposedPorts(6379);

  private StringRedisTemplate admin;

  private static void unavailable(Throwable e) {
    assertThat(e)
        .isInstanceOfSatisfying(
            GeneralException.class,
            g -> assertThat(g.getStatus()).isEqualTo(ValkeyExceptionStatus.VALKEY_UNAVAILABLE));
  }

  private ApplicationContextRunner app(String service) {
    return new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(DataRedisAutoConfiguration.class, ValkeyAutoConfiguration.class))
        .withPropertyValues(
            "spring.data.redis.host=" + VALKEY.getHost(),
            "spring.data.redis.port=" + VALKEY.getMappedPort(6379),
            "spring.data.redis.username=customer-gw",
            "spring.data.redis.password=valkey-it",
            "org4j.valkey.service=" + service);
  }

  @BeforeEach
  void emptyValkey() {
    if (admin == null) {
      RedisStandaloneConfiguration config =
          new RedisStandaloneConfiguration(VALKEY.getHost(), VALKEY.getMappedPort(6379));
      config.setUsername("it-admin");
      config.setPassword("admin-it");
      LettuceConnectionFactory factory = new LettuceConnectionFactory(config);
      factory.afterPropertiesSet();
      factory.start();
      admin = new StringRedisTemplate(factory);
    }
    admin.delete(admin.keys("*"));
  }

  @Test
  void aCounterCountsUnderTheServicePrefixAndExpiresWithItsWindow() {
    app("customer-gw")
        .run(
            context -> {
              ValkeyKeys keys = context.getBean(ValkeyKeys.class);
              assertThat(keys.increment("sends", "n1", Duration.ofMinutes(10))).isEqualTo(1);
              assertThat(keys.increment("sends", "n1", Duration.ofMinutes(10))).isEqualTo(2);
              assertThat(keys.count("sends", "n1")).isEqualTo(2);
              assertThat(keys.count("sends", "n2")).isZero();
              assertThat(admin.keys("*")).containsExactly("customer-gw:sends:n1");
              assertThat(keys.expiresIn("sends", "n1"))
                  .hasValueSatisfying(
                      left ->
                          assertThat(left)
                              .isBetween(Duration.ofMinutes(9), Duration.ofMinutes(10)));
            });
  }

  @Test
  void theWindowStartsWithTheFirstCountAndALaterCountDoesNotExtendIt() throws Exception {
    app("customer-gw")
        .run(
            context -> {
              ValkeyKeys keys = context.getBean(ValkeyKeys.class);
              keys.increment("sends", "n1", Duration.ofSeconds(1));
              keys.increment("sends", "n1", Duration.ofHours(1));
              Thread.sleep(1500);
              assertThat(keys.count("sends", "n1")).isZero();
              assertThat(keys.increment("sends", "n1", Duration.ofSeconds(1))).isEqualTo(1);
            });
  }

  @Test
  void aValueIsTakenOnceAndThenIsGone() {
    app("customer-gw")
        .run(
            context -> {
              ValkeyKeys keys = context.getBean(ValkeyKeys.class);
              keys.put("ticket", "t1", "session-1", Duration.ofMinutes(1));
              assertThat(admin.keys("*")).containsExactly("customer-gw:ticket:t1");
              assertThat(keys.expiresIn("ticket", "t1")).isPresent();

              assertThat(keys.take("ticket", "t1")).hasValue("session-1");
              assertThat(keys.take("ticket", "t1")).isEmpty();
              assertThat(keys.take("ticket", "never")).isEmpty();
            });
  }

  @Test
  void aValueIsGoneAfterItsTtl() throws Exception {
    app("customer-gw")
        .run(
            context -> {
              ValkeyKeys keys = context.getBean(ValkeyKeys.class);
              keys.put("ticket", "t1", "session-1", Duration.ofSeconds(1));
              Thread.sleep(1500);
              assertThat(keys.take("ticket", "t1")).isEmpty();
            });
  }

  @Test
  void aCounterThatLostItsExpiryGetsItOnTheNextCount() {
    admin.opsForValue().set("customer-gw:sends:n1", "3");
    app("customer-gw")
        .run(
            context -> {
              ValkeyKeys keys = context.getBean(ValkeyKeys.class);
              assertThat(keys.expiresIn("sends", "n1")).isEmpty();
              assertThat(keys.increment("sends", "n1", Duration.ofMinutes(5))).isEqualTo(4);
              assertThat(keys.expiresIn("sends", "n1")).isPresent();
            });
  }

  @Test
  void aLimitRefusesPastItsMaximumWithTheTimeLeftAndAResetClearsIt() {
    app("customer-gw")
        .run(
            context -> {
              ValkeyKeys keys = context.getBean(ValkeyKeys.class);
              Duration window = Duration.ofMinutes(15);
              assertThat(keys.hit("checks", "c1", 2, window)).isEmpty();
              assertThat(keys.hit("checks", "c1", 2, window)).isEmpty();
              assertThat(keys.hit("checks", "c1", 2, window))
                  .hasValueSatisfying(
                      wait -> assertThat(wait).isBetween(Duration.ofMinutes(14), window));
              keys.reset("checks", "c1");
              assertThat(keys.count("checks", "c1")).isZero();
              assertThat(keys.hit("checks", "c1", 2, window)).isEmpty();
            });
  }

  @Test
  void anotherServicesPrefixIsRefusedByTheAclAndNothingIsWritten() {
    app("admin-gw")
        .run(
            context ->
                assertThatThrownBy(
                        () ->
                            context
                                .getBean(ValkeyKeys.class)
                                .increment("sends", "n1", Duration.ofMinutes(1)))
                    .satisfies(ValkeyKeysIT::unavailable));
    assertThat(admin.keys("*")).isEmpty();
  }

  @Test
  void aValkeyThatCannotBeReachedIsUnavailable() {
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(DataRedisAutoConfiguration.class, ValkeyAutoConfiguration.class))
        .withPropertyValues(
            "spring.data.redis.host=" + VALKEY.getHost(),
            "spring.data.redis.port=1",
            "spring.data.redis.timeout=1s",
            "spring.data.redis.connect-timeout=1s",
            "org4j.valkey.service=customer-gw")
        .run(
            context ->
                assertThatThrownBy(() -> context.getBean(ValkeyKeys.class).count("sends", "n1"))
                    .satisfies(ValkeyKeysIT::unavailable));
  }

  @Test
  void aLockCanBeAcquiredAndReleasedAtomically() {
    app("customer-gw")
        .run(
            context -> {
              ValkeyLocks locks = context.getBean(ValkeyLocks.class);
              Optional<String> token = locks.tryLock("payout", "p1", Duration.ofMinutes(1));
              assertThat(token).isPresent();
              assertThat(admin.opsForValue().get("customer-gw:payout:p1")).isEqualTo(token.get());

              boolean released = locks.unlock("payout", "p1", token.get());
              assertThat(released).isTrue();
              assertThat(admin.keys("*")).isEmpty();
            });
  }

  @Test
  void aLockCannotBeAcquiredTwiceConcurrently() {
    app("customer-gw")
        .run(
            context -> {
              ValkeyLocks locks = context.getBean(ValkeyLocks.class);
              Optional<String> first = locks.tryLock("payout", "p1", Duration.ofMinutes(1));
              assertThat(first).isPresent();

              Optional<String> second = locks.tryLock("payout", "p1", Duration.ofMinutes(1));
              assertThat(second).isEmpty();

              locks.unlock("payout", "p1", first.get());
              Optional<String> third = locks.tryLock("payout", "p1", Duration.ofMinutes(1));
              assertThat(third).isPresent();
              locks.unlock("payout", "p1", third.get());
            });
  }

  @Test
  void aLockReleasedWithWrongTokenIsRefusedAndKeyRemains() {
    app("customer-gw")
        .run(
            context -> {
              ValkeyLocks locks = context.getBean(ValkeyLocks.class);
              Optional<String> token = locks.tryLock("payout", "p1", Duration.ofMinutes(1));
              assertThat(token).isPresent();

              boolean released = locks.unlock("payout", "p1", "wrong-token");
              assertThat(released).isFalse();
              assertThat(admin.opsForValue().get("customer-gw:payout:p1")).isEqualTo(token.get());

              locks.unlock("payout", "p1", token.get());
              assertThat(admin.keys("*")).isEmpty();
            });
  }

  @Test
  void aLockExpiresAfterTtlAndCanBeReacquired() throws Exception {
    app("customer-gw")
        .run(
            context -> {
              ValkeyLocks locks = context.getBean(ValkeyLocks.class);
              Optional<String> token = locks.tryLock("payout", "p1", Duration.ofMillis(500));
              assertThat(token).isPresent();

              Thread.sleep(700);

              Optional<String> next = locks.tryLock("payout", "p1", Duration.ofMinutes(1));
              assertThat(next).isPresent();
              locks.unlock("payout", "p1", next.get());
            });
  }

  @Test
  void withLockExecutesActionAndReleasesLock() {
    app("customer-gw")
        .run(
            context -> {
              ValkeyLocks locks = context.getBean(ValkeyLocks.class);
              AtomicBoolean executed = new AtomicBoolean(false);
              String result =
                  locks.withLock(
                      "payout",
                      "p1",
                      Duration.ofMinutes(1),
                      () -> {
                        executed.set(true);
                        return "payout-result";
                      });

              assertThat(result).isEqualTo("payout-result");
              assertThat(executed).isTrue();
              assertThat(admin.keys("*")).isEmpty();
            });
  }

  @Test
  void withLockThrowsLockHeldWhenResourceIsLocked() {
    app("customer-gw")
        .run(
            context -> {
              ValkeyLocks locks = context.getBean(ValkeyLocks.class);
              Optional<String> held = locks.tryLock("payout", "p1", Duration.ofMinutes(1));
              assertThat(held).isPresent();

              assertThatThrownBy(
                      () ->
                          locks.withLock(
                              "payout", "p1", Duration.ofMinutes(1), () -> "unreachable"))
                  .isInstanceOfSatisfying(
                      GeneralException.class,
                      e ->
                          assertThat(e.getStatus())
                              .isEqualTo(ValkeyExceptionStatus.VALKEY_LOCK_HELD));

              locks.unlock("payout", "p1", held.get());
            });
  }
}
