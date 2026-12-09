# Releasing

Set `mavenCentralUsername` and `mavenCentralPassword` (a Central Portal token) in `~/.gradle/gradle.properties`, bump
`VERSION_NAME` in `gradle.properties`, then sign with the local gpg agent and release:

```bash
./gradlew publishAndReleaseToMavenCentral -Psigning.gnupg.keyName=<key id> -Psigning.gnupg.executable=gpg
```

Then tag the commit (`git tag vX.Y.Z`), push the tag, and create a GitHub release with notes.
