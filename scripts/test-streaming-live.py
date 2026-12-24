#!/usr/bin/env python3
"""Run the real streaming provider on the JVM without Android's mocked network platform.

Requires Python 3, Java 21 and the Android SDK used by the normal Gradle build.
Respects the inherited HTTP(S) proxy and keeps TLS certificate verification enabled.
"""

import argparse
import locale
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from urllib.parse import urlparse
from urllib.request import urlopen


def groovy_string(value):
    return "'" + str(value).replace("\\", "\\\\").replace("'", "\\'") + "'"


def portable_path(value):
    return value.replace("\\", "/")


def redact_urls(value):
    return re.sub(r"https?://[^\s\"<>]+", "[URL redacted]", value)


def java_argument(value):
    # Java launcher @files use their own quoted-string rules, not shell quoting or JSON.
    escaped = str(value).replace("\\", "\\\\").replace('"', '\\"')
    for character, replacement in (("\n", "\\n"), ("\r", "\\r"), ("\t", "\\t"), ("\f", "\\f")):
        escaped = escaped.replace(character, replacement)
    return '"' + escaped + '"'


def java_command(java, arguments, argument_file):
    # Android's full test classpath exceeds Windows' CreateProcess command-line limit.
    # The native launcher reads @files in the system encoding, even on Java 21 where
    # file.encoding defaults to UTF-8. locale.getencoding also ignores Python's UTF-8 mode.
    encoding = locale.getencoding() if hasattr(locale, "getencoding") else locale.getpreferredencoding(False)
    argument_file.write_text("\n".join(java_argument(value) for value in arguments) + "\n",
                             encoding=encoding)
    return [java, "@" + str(argument_file)]


def subprocess_options():
    # These are unattended build/test helpers, including when Python itself has a console.
    return {"creationflags": subprocess.CREATE_NO_WINDOW} if os.name == "nt" else {}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--skip-compile", action="store_true", help="Use already compiled tests")
    parser.add_argument("--maven-base-url", default="https://repo.maven.apache.org/maven2")
    parser.add_argument("--output", default="validation/live-standalone.log")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    mirror = args.maven_base_url.rstrip("/")
    if urlparse(mirror).scheme != "https":
        parser.error("The Maven base URL must use HTTPS")
    output = (root / args.output).resolve()
    output.parent.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory(prefix="retro-streaming-live-") as temporary:
        scratch = Path(temporary)
        classpath_file = scratch / "classpath.txt"
        initializer = scratch / "live.init.gradle"
        initializer.write_text("""
settingsEvaluated { settings ->
    [settings.pluginManagement.repositories, settings.dependencyResolutionManagement.repositories]
        .each { repositories ->
            repositories.each { repository ->
                if (repository instanceof org.gradle.api.artifacts.repositories.MavenArtifactRepository &&
                    repository.url.host == 'repo.maven.apache.org') {
                    repository.setUrl(MIRROR)
                }
            }
        }
}
gradle.beforeProject { app ->
    if (app.path != ':app') return
    app.tasks.register('exportStreamingLiveClasspath') {
        doLast {
            def test = app.tasks.named('testNormalDebugUnitTest').get()
            new File(DESTINATION).setText(test.classpath.asPath, 'UTF-8')
        }
    }
}
""".replace("MIRROR", groovy_string(mirror))
            .replace("DESTINATION", groovy_string(classpath_file)), encoding="utf-8")
        gradle = [str(root / ("gradlew.bat" if os.name == "nt" else "gradlew"))]
        if not args.skip_compile:
            gradle.append(":app:compileNormalDebugUnitTestKotlin")
        gradle += [":app:exportStreamingLiveClasspath", "--no-configuration-cache", "-I", str(initializer)]
        with output.with_suffix(".build.log").open("w", encoding="utf-8") as log:
            # Batch wrappers require cmd.exe. Passing the argument list keeps Python's Windows
            # quoting for repository and temporary paths that contain spaces.
            result = subprocess.run(gradle, cwd=root, stdout=log, stderr=subprocess.STDOUT,
                                    shell=os.name == "nt", **subprocess_options())
        if result.returncode:
            print("Gradle classpath export failed; see", output.with_suffix(".build.log"))
            return result.returncode

        entries = [entry for entry in classpath_file.read_text(encoding="utf-8").strip().split(os.pathsep)
                   if entry]
        interceptor = next((portable_path(p) for p in entries
                            if "/logging-interceptor/" in portable_path(p)), "")
        match = re.search(r"/logging-interceptor/([^/]+)/", interceptor)
        if not match:
            raise RuntimeError("Cannot identify the resolved OkHttp version")
        version = match.group(1)
        jvm_jar = scratch / "okhttp-jvm.jar"
        artifact = f"{mirror}/com/squareup/okhttp3/okhttp-jvm/{version}/okhttp-jvm-{version}.jar"
        with urlopen(artifact, timeout=45) as response, jvm_jar.open("wb") as destination:
            shutil.copyfileobj(response, destination)
        # Android OkHttp selects android.util.Log, which Android's unit-test stub cannot execute.
        filtered = [entry for entry in entries if Path(entry).name != "android.jar" and
                    "okhttp-release" not in portable_path(entry) and
                    "/okhttp-android/" not in portable_path(entry)]
        java_home = os.getenv("JAVA_HOME")
        java_name = "java.exe" if os.name == "nt" else "java"
        java = str(Path(java_home) / "bin" / java_name) if java_home else shutil.which(java_name)
        if not java:
            raise RuntimeError("Java 21 is required")
        arguments = []
        system_truststore = Path("/etc/ssl/certs/java/cacerts")
        if system_truststore.exists():
            arguments.append(f"-Djavax.net.ssl.trustStore={system_truststore}")
        proxy = urlparse(os.getenv("HTTPS_PROXY", os.getenv("HTTP_PROXY", "")))
        if proxy.hostname:
            for scheme in ("http", "https"):
                arguments += [f"-D{scheme}.proxyHost={proxy.hostname}",
                              f"-D{scheme}.proxyPort={proxy.port or 8080}"]
        arguments += ["-cp", os.pathsep.join([str(jvm_jar)] + filtered),
                      "org.junit.runner.JUnitCore",
                      "code.name.monkey.retromusic.streaming.StreamingLiveTest"]
        command = java_command(java, arguments, scratch / "live-java.args")
        environment = dict(os.environ, RETRO_STREAMING_LIVE_TEST="true")
        try:
            result = subprocess.run(command, cwd=root, env=environment, capture_output=True,
                                    text=True, encoding="utf-8", errors="replace", timeout=300,
                                    **subprocess_options())
            raw_evidence = result.stdout + result.stderr
            exit_code = result.returncode
        except subprocess.TimeoutExpired as failure:
            partial = [failure.stdout or b"", failure.stderr or b""]
            raw_evidence = "".join(value.decode("utf-8", errors="replace")
                                   if isinstance(value, bytes) else value for value in partial)
            raw_evidence += "\nLive smoke timed out after 300 seconds.\n"
            exit_code = 124
        # Signed audio URLs can appear in network-library exception messages.
        evidence = redact_urls(raw_evidence)
        output.write_text(evidence, encoding="utf-8")
        print(evidence, end="")
        print("Live smoke evidence:", output)
        return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
