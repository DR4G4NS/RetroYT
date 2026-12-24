#!/usr/bin/env python3
"""Bundle committed project source and exact copyleft source artifacts for releases.

Fail before release publication if a source artifact is unavailable. This does
not include signing material or export ignored workspace files.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import tarfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
INVENTORY = 'app/src/main/assets/third-party-dependencies.json'


def git(*args):
    return subprocess.check_output(['git', '-C', str(ROOT), *args])


def download(url):
    request = urllib.request.Request(url, headers={'User-Agent': 'RetroYT-source-distribution/1.0'})
    with urllib.request.urlopen(request, timeout=30) as response:
        data = response.read(64 * 1024 * 1024 + 1)
    if len(data) > 64 * 1024 * 1024:
        raise ValueError('Source archive exceeds size limit: ' + url)
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=ROOT / 'build/publication/RetroYT-corresponding-source.tar.gz')
    args = parser.parse_args()
    if git('status', '--porcelain', '--untracked-files=no').strip():
        raise ValueError('Commit tracked changes before bundling: APK and source must use the same revision')
    revision = git('rev-parse', 'HEAD').decode().strip()
    timestamp = int(git('show', '-s', '--format=%ct', 'HEAD'))
    inventory = json.loads(git('show', 'HEAD:' + INVENTORY))
    artifacts = {}
    records = []
    for row in inventory:
        if not any(license.startswith(('GPL-', 'LGPL-', 'MPL-', 'EPL-')) for license in row['licenses']):
            continue
        group, name, version = row['coordinate'].split(':')
        if not all(re.fullmatch(r'[\w.-]+', value) for value in (group, name, version)):
            raise ValueError('Unsupported artifact coordinate: ' + row['coordinate'])
        if (group, name) == ('com.android.tools', 'desugar_jdk_libs'):
            # Upstream does not publish a sources.jar or version tag. Pin the
            # release-preparation revision that declares and implements 2.1.5.
            if version != '2.1.5':
                raise ValueError('Review and pin the new desugar_jdk_libs source revision')
            source_revision = '73170c345e6a762fc6a1f0301bb15218850023ef'
            url = f'https://codeload.github.com/google/desugar_jdk_libs/tar.gz/{source_revision}'
            data = download(url)
            with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
                if not any(entry.name.endswith('/LICENSE') for entry in archive.getmembers()):
                    raise ValueError('OpenJDK source archive has no license')
            path = f'dependency-sources/desugar_jdk_libs-{version}.tar.gz'
            artifacts[path] = data
            records.append({'coordinate': row['coordinate'], 'licenses': row['licenses'],
                            'url': url, 'sourceRevision': source_revision, 'path': path,
                            'sha256': hashlib.sha256(data).hexdigest(), 'includesBuildScripts': True})
            continue
        base = 'https://jitpack.io' if group.startswith('com.github.') else 'https://repo.maven.apache.org/maven2'
        filename = f'{name}-{version}-sources.jar'
        url = f'{base}/{group.replace(".", "/")}/{name}/{version}/{filename}'
        data = download(url)
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            if not any(entry.endswith(('.java', '.kt')) for entry in archive.namelist()):
                raise ValueError('Source artifact has no Java/Kotlin source: ' + row['coordinate'])
            if archive.testzip():
                raise ValueError('Corrupt source artifact: ' + row['coordinate'])
        path = f'dependency-sources/{group}/{filename}'
        artifacts[path] = data
        records.append({'coordinate': row['coordinate'], 'licenses': row['licenses'],
                        'url': url, 'path': path, 'sha256': hashlib.sha256(data).hexdigest()})
        # GPL corresponding source also needs the extractor's own build scripts.
        if group == 'com.github.TeamNewPipe' and name == 'NewPipeExtractor':
            url = f'https://codeload.github.com/TeamNewPipe/NewPipeExtractor/tar.gz/refs/tags/{version}'
            data = download(url)
            with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
                if not any(entry.name.endswith(('/build.gradle', '/build.gradle.kts')) for entry in archive.getmembers()):
                    raise ValueError('Extractor source archive has no build script')
            path = f'dependency-sources/NewPipeExtractor-{version}.tar.gz'
            artifacts[path] = data
            records.append({'coordinate': row['coordinate'], 'url': url, 'path': path,
                            'sha256': hashlib.sha256(data).hexdigest(), 'includesBuildScripts': True})
    if not records:
        raise ValueError('No copyleft sources selected; check the committed license inventory')
    artifacts['project-source.tar'] = git('archive', '--format=tar', 'HEAD')
    artifacts['source-manifest.json'] = (json.dumps({'projectRevision': revision,
        'projectSourceSha256': hashlib.sha256(artifacts['project-source.tar']).hexdigest(),
        'dependencies': records}, indent=2) + '\n').encode()
    artifacts['BUILD.txt'] = (f'RetroYT revision {revision}\n\n'
        'Extract project-source.tar into a directory. The project includes native LAME/Shine\n'
        'sources, their build integration, GPL/LGPL texts and third-party notices.\n'
        'Use Java 21, Android SDK 36, and the NDK/CMake versions in gradle/libs.versions.toml.\n'
        'Run ./gradlew :app:assembleNormalRelease. Configure your own signing key; no private\n'
        'signing material is needed to compile or included in this bundle. Without signing\n'
        'properties, local builds use a debug key. Internet access resolves Maven dependencies.\n'
        'The dependency-sources directory contains exact sources artifacts for the committed\n'
        'copyleft runtime dependencies and the extractor/OpenJDK source trees with build scripts.\n'
        'To modify a Java library, build its source, publish the replacement to a local Maven\n'
        'repository and point its dependency at that artifact. Native libraries can be\n'
        'modified directly in app/src/main/cpp and rebuilt using the same Gradle task.\n'
        'An independently signed APK can be installed; changing the signing key requires\n'
        'uninstalling a differently signed installation first.\n'
        'See project docs/SOURCE_DISTRIBUTION.md and source-manifest.json.\n').encode()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.output.with_suffix(args.output.suffix + '.tmp')
    try:
        with tarfile.open(temporary, 'w:gz') as archive:
            for name, data in sorted(artifacts.items()):
                entry = tarfile.TarInfo(name)
                entry.size, entry.mtime, entry.mode = len(data), timestamp, 0o644
                archive.addfile(entry, io.BytesIO(data))
        temporary.replace(args.output)
    finally:
        temporary.unlink(missing_ok=True)
    print(f'Bundled {len(records)} dependency source archives for {revision}: {args.output}')


if __name__ == '__main__':
    main()
