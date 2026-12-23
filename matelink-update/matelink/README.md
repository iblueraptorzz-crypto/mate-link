# MateLink
In game: `/mate create`, then your friend runs `/mate join CODE`. Also `/mate code`, `/mate leave`.

## Build (needs JDK 25 and Gradle 9.5.1)
    gradle clean build -Pmc=1.21.11
    gradle clean build -Pmc=26.1.2    (covers 26.1.x)
    gradle clean build -Pmc=26.2
The jar lands in build/libs.

## Build without installing anything
1. Make a new GitHub repository and upload everything in this folder, including .github.
2. Open the Actions tab and wait for the build.
3. Download the jar for your version from the bottom of the run page.

## Install
Both players need Fabric Loader, Fabric API and this jar in the mods folder.
Data goes through the free public broker broker.hivemq.com, encrypted with your team code.
