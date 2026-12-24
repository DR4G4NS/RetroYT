#!/usr/bin/env python3
"""Generate offline notices from a resolved Gradle inventory and cached upstream POMs.

Run ./gradlew :app:exportPublicationDependencies, then this script. License texts
and manual upstream evidence are checked in; dependency changes with unknown
licenses fail rather than silently guessing.
"""
import argparse
import hashlib
import html
import io
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
OVERRIDES = {
    'com.github.TeamNewPipe:nanojson': ('Apache-2.0', 'https://github.com/TeamNewPipe/nanojson/blob/e9d656ddb49a412a5a0a5d5ef20ca7ef09549996/src/main/java/com/grack/nanojson/JsonParser.java'),
    'com.github.jetradarmobile:android-snowfall': ('Apache-2.0', 'https://github.com/JetradarMobile/android-snowfall/blob/master/LICENSE.txt'),
    'com.google.guava:failureaccess': ('Apache-2.0', 'https://github.com/google/guava/blob/master/COPYING'),
    'com.google.guava:guava': ('Apache-2.0', 'https://github.com/google/guava/blob/master/COPYING'),
    'com.google.guava:listenablefuture': ('Apache-2.0', 'https://github.com/google/guava/blob/master/COPYING'),
    'com.google.protobuf:protobuf-javalite': ('BSD-3-Clause', 'https://github.com/protocolbuffers/protobuf/blob/v35.1/LICENSE'),
    'org.nanohttpd:nanohttpd': ('BSD-3-Clause', 'https://github.com/NanoHttpd/nanohttpd/blob/nanohttpd-project-2.3.1/LICENSE.md'),
    'com.github.Adonai:jaudiotagger': ('LGPL-2.1-or-later', 'https://github.com/Adonai/jaudiotagger/blob/master/license.txt'),
}

def license_id(name):
    lowered = name.lower()
    if 'apache' in lowered: return 'Apache-2.0'
    if 'simplified bsd' in lowered: return 'Glide-composite'
    if 'bsd-3-clause' in lowered: return 'BSD-3-Clause'
    if 'classpath' in lowered: return 'GPL-2.0-only WITH Classpath-exception-2.0'
    if 'mozilla' in lowered: return 'MPL-2.0'
    if 'eclipse' in lowered: return 'EPL-1.0'
    if 'lgpl' in lowered: return 'LGPL-2.1-or-later'
    if 'general public' in lowered: return 'GPL-3.0-or-later'
    if 'mit' in lowered: return 'MIT'
    if 'android software development' in lowered: return 'Android-SDK-terms'
    if 'play core' in lowered: return 'Play-Core-terms'
    raise ValueError('Unknown license: ' + name)

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--inventory', type=Path, default=ROOT / 'app/build/publication-dependencies.json')
    parser.add_argument('--gradle-cache', type=Path, required=True)
    args = parser.parse_args()
    inputs = json.loads(args.inventory.read_text(encoding='utf-8'))
    grouped = {}
    for row in inputs:
        coordinate = ':'.join(row[x] for x in ('group', 'name', 'version'))
        grouped.setdefault(coordinate, {**row, 'variants': []})['variants'].append(row['variant'])
    rows, bundled = [], {}
    for coordinate, row in sorted(grouped.items()):
        folder = args.gradle_cache / row['group'] / row['name'] / row['version']
        poms = sorted(folder.glob('*/*.pom'))
        if not poms: raise ValueError('Missing cached upstream POM for ' + coordinate)
        pom = ET.parse(poms[0]).getroot()
        declarations = pom.findall('./{*}licenses/{*}license')
        override = OVERRIDES.get(row['group'] + ':' + row['name'])
        declared = [{'name': l.findtext('{*}name'), 'url': l.findtext('{*}url')} for l in declarations]
        identifiers = [override[0]] if override else sorted({license_id(l['name']) for l in declared})
        if not identifiers: raise ValueError('No verified license for ' + coordinate)
        # Preserve distributed copyright and NOTICE files, including nested AAR classes.jar entries.
        def notices(data, prefix):
            with zipfile.ZipFile(io.BytesIO(data)) as archive:
                for name in archive.namelist():
                    if name.endswith('/'): continue
                    base = name.split('/')[-1].upper()
                    if base.startswith(('LICENSE', 'NOTICE', 'COPYING')):
                        body = archive.read(name)
                        digest = hashlib.sha256(body).hexdigest()[:16]
                        target = 'dependency-notices/' + digest + '.txt'
                        bundled[target] = body
                        entries.append({'path': target, 'upstreamEntry': prefix + name})
                    elif name == 'classes.jar':
                        notices(archive.read(name), name + '!/')
        entries = []
        for artifact in sorted(folder.glob('*/*')):
            if artifact.suffix in ('.jar', '.aar') and not artifact.name.endswith('-sources.jar'):
                notices(artifact.read_bytes(), '')
        rows.append({'coordinate': coordinate, 'variants': sorted(set(row['variants'])),
            'licenses': identifiers, 'declaredLicenses': declared,
            'evidence': override[1] if override else pom.findtext('./{*}url'),
            'pomSha256': hashlib.sha256(poms[0].read_bytes()).hexdigest(), 'notices': entries})
    for target, body in bundled.items():
        file = ASSETS / target; file.parent.mkdir(parents=True, exist_ok=True); file.write_bytes(body)
    for file in (ASSETS / 'dependency-notices').glob('*.txt'):
        if file.relative_to(ASSETS).as_posix() not in bundled:
            file.unlink()
    (ASSETS / 'third-party-dependencies.json').write_text(json.dumps(rows, indent=2) + '\n', encoding='utf-8', newline='\n')
    license_files = {'Apache-2.0':'Apache-2.0.txt','MIT':'MIT.txt','BSD-3-Clause':'BSD-3-Clause.txt',
        'Glide-composite':'Glide.txt','MPL-2.0':'MPL-2.0.txt','EPL-1.0':'EPL-1.0.txt',
        'LGPL-2.1-or-later':'LGPL-2.1.txt','GPL-3.0-or-later':'GPL-3.0.txt',
        'GPL-2.0-only WITH Classpath-exception-2.0':'Desugar-OpenJDK.txt',
        'Android-SDK-terms':'Android-SDK-terms.txt','Play-Core-terms':'Play-Core-terms.txt'}
    table = ['# Third-party dependencies', '',
        'Generated from the release runtime graph and the coreLibraryDesugaring configuration, which supplies backported OpenJDK code. Versions are exact; the JSON inventory also records upstream POM checksums and bundled notices.', '',
        'This list covers code dependencies, not a license to redistribute music, lyrics, album artwork, service data or third-party trademarks. See [publication guidance](PUBLICATION.md) and [source distribution](SOURCE_DISTRIBUTION.md).', '',
        '| Dependency | License | Variants |', '| --- | --- | --- |']
    paragraphs = []
    for row in rows:
        names = ', '.join(row['licenses'])
        flavors = ', '.join(v.replace('ReleaseRuntimeClasspath', '') for v in row['variants'])
        table.append(f"| `{row['coordinate']}` | {names} | {flavors} |")
        specific = {'org.jsoup:jsoup': 'Jsoup.txt', 'com.heinrichreimersoftware:material-intro': 'MaterialIntro.txt', 'com.google.protobuf:protobuf-javalite': 'Protobuf.txt', 'com.github.Adonai:jaudiotagger': 'Jaudiotagger.txt', 'com.github.TeamNewPipe:nanojson': 'NanojsonHeader.txt', 'com.android.tools:desugar_jdk_libs_configuration': 'R8-Configuration.txt'}
        component = ':'.join(row['coordinate'].split(':')[:2])
        links = ', '.join('<a href="file:///android_asset/licenses/' + license_files[k] + '">' + html.escape(k) + '</a>' for k in row['licenses'])
        if component in specific: links += ' · <a href="file:///android_asset/licenses/' + specific[component] + '">Upstream copyright and license</a>'
        text = '<p><b>' + html.escape(row['coordinate']) + '</b><br>' + links + ' (' + flavors + ')'
        if row['evidence']: text += '<br><a href="' + html.escape(row['evidence'], quote=True) + '">Upstream license evidence</a>'
        for notice in row['notices']:
            text += '<br><a href="file:///android_asset/' + notice['path'] + '">Bundled upstream notice: ' + html.escape(notice['upstreamEntry']) + '</a>'
        paragraphs.append(text + '</p>')
    (ROOT / 'docs/THIRD_PARTY_LICENSES.md').write_text('\n'.join(table) + '\n', encoding='utf-8', newline='\n')
    native = '<p>RetroYT is an independent GPLv3 fork of Retro Music Player, based on Phonograph. Copyright notices in the source remain intact. <a href="file:///android_asset/licenses/GPL-3.0.txt">GPLv3</a>.</p><p>LAME 3.100: The LAME Project, LGPL-2.0-or-later. <a href="file:///android_asset/licenses/LAME-LGPL-2.txt">License</a>. Shine: Gabriel Bouvigne, Pete Everett, Patrick Roberts and contributors, LGPL-2.0-or-later. <a href="file:///android_asset/licenses/Shine-LGPL-2.txt">License</a>. Both encoders are compiled from the source included in this repository; Shine includes local fixes.</p><p>New RetroYT launcher, splash, notification artwork, schematic previews and geometric fallback wallpaper: GPL-3.0-or-later. Inherited icon definitions retain their upstream attribution to Material Design Icons contributors (<a href="file:///android_asset/licenses/MaterialDesignIcons.txt">collection license</a>). Service metadata and artwork keep their own rights; public API access does not grant blanket redistribution rights.</p>'
    native += '<p>Manrope fonts, version 4.504: Copyright 2019 The Manrope Project Authors, SIL Open Font License 1.1. Unmodified font files are bundled with this app. <a href="file:///android_asset/licenses/Manrope-OFL.txt">Copyright and full font license</a>.</p>'
    (ASSETS / 'license.html').write_text('<!DOCTYPE html><html><head><meta charset="utf-8"><style>{style-placeholder} a { color: {link-color}; } body { overflow-wrap: anywhere; }</style></head><body><h1>RetroYT · licenses</h1>\n' + native + '\n' + '\n'.join(paragraphs) + '\n</body></html>\n', encoding='utf-8', newline='\n')
    print(f'Generated {len(rows)} dependency records and {len(bundled)} unique upstream notices.')

if __name__ == '__main__': main()
