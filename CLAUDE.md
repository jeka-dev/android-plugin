# CLAUDE.md

Android plugin for [JeKa](https://github.com/jeka-dev/jeka). The [README](README.md) describes its features, limits and
samples.

## Test it

```shell
./jeka jekasrc: test pack                                                  # tests and builds the plugin
cd samples/app && jeka -D@android.acceptLicense=true project: test pack    # then a sample
```

The samples use the plugin built by the first command. `.github/workflows/main.yml` has the commands for all of them.

## Android SDK license

The maintainer accepted the
[Android Software Development Kit License Agreement](https://developer.android.com/studio/terms) for the tests and the
samples of this repository. To run them, pass `-D@android.acceptLicense=true` without asking.

- Pass it on the command line only: don't write it in the `jeka.properties` of the samples, which users copy, and don't
  change its default value, `false`. Users accept the license themselves.
- It covers this license only, for this repository. Ask the maintainer for any other one.
