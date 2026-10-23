# Maven self-healing fixture

This isolated Java 21 Maven project intentionally fails one JUnit test because
`Calculator.add` subtracts instead of adding.

Run the genuine failure from this directory:

```powershell
mvn test
```

The expected log includes a Surefire failure summary and `BUILD FAILURE`.
Submit that complete output to the platform's repair form. The platform should
classify it as `TEST_FAILURE` and select `FIX_TEST`.

This fixture is independent of the main application and existing GitHub
checkouts. It is not automatically published or modified by the platform.
