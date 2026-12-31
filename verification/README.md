# Verification harness (no Gradle / no Android SDK required)

- `Harness.java` mirrors the Kotlin unit tests in `app/src/test/` as plain Java checks.
- `Sim.java` is a closed-loop simulation with **assumed** Flappy-like physics. It is not calibrated to the
  real game and must not be read as a success rate for Telegram. It is useful only for comparing controller
  settings under latency and detector misses.
- The `.java` files are ports of the Kotlin sources; they must be kept in sync manually.

Run: `sh verification/run.sh`

Порт должен совпадать с текущей Kotlin-логикой; CI запускает его вместе с JVM-тестами. Последняя синхронизация включает ожидание новой детекции без disarm после четырёх промахов и тест цвета рамки оверлея.
