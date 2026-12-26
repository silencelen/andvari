#!/usr/bin/env python3
"""Unpacks the web journeys report for the count job (.github/workflows/web-journeys.yml), by name and nothing else.

usage: journey-unzip.py <zip file> <directory>

The count job fetches the test job's artifact by its id, as the zip the GitHub API serves, and this writes its
members into <directory> with python's own zipfile; nothing in the zip is run. Only these members are taken, each
at the top of the zip: web-vitest.json, vitest-retry.json and vitest-exit.txt. It fails (UNZIP_EXIT=1), and writes
nothing, when the file is not a zip that reads, or holds any other member (another name, a directory, a name with a
path in it) or a member twice. It also fails when the members unpack to more than LIMIT bytes in all, counted as
they are written, so one large member and several smaller ones are held alike; or when <directory> already holds one
of those names. A member the zip lacks is not a fault here: the count fails on a missing report, retry report or
exit code.

LIMIT is 32 MiB. A full local run of the whole web suite wrote a json report of 3,540,561 bytes and a retry report
of 2,688,079 bytes (format 2; format 3 adds one short field a test), about 5.9 MiB together, and the exit code is a
few bytes. 32 MiB is more than five times that, which leaves room for the suite to grow and for the longer failure
messages of a failing run, and still stops a zip that would fill the runner's disk. The workflow's fetch step also
refuses a zip whose size, as the API reports it, is over the same number before it fetches it: that bounds the
download, and this LIMIT bounds what the zip unpacks to.

It prints one JOURNEY_FAULT line per reason, an UNZIPPED line on success, and last UNZIP_EXIT=0 or UNZIP_EXIT=1,
and exits with that number.
"""
import os
import sys
import zipfile

NAMES = ('web-vitest.json', 'vitest-retry.json', 'vitest-exit.txt')
LIMIT = 32 * 1024 * 1024
CHUNK = 1024 * 1024
USAGE = 'usage: journey-unzip.py <zip file> <directory>'


def finish(faults):
    for f in faults:
        print('JOURNEY_FAULT ' + f)
    code = 1 if faults else 0
    print('UNZIP_EXIT=%d' % code)
    sys.exit(code)


def main(argv):
    if len(argv) != 3:
        finish([USAGE])
    src, dest = argv[1:]
    written = []
    try:
        with zipfile.ZipFile(src) as z:
            infos = z.infolist()
            faults = []
            seen = set()
            for info in infos:
                if info.filename not in NAMES:
                    faults.append('the report zip holds a member it should not: %s' % ascii(info.filename))
                elif info.filename in seen:
                    faults.append('the report zip holds %s twice' % info.filename)
                seen.add(info.filename)
            if faults:
                finish(faults)
            os.makedirs(dest, exist_ok=True)
            total = 0
            for info in infos:
                with z.open(info) as member, open(os.path.join(dest, info.filename), 'xb') as out:
                    written.append(os.path.join(dest, info.filename))
                    while True:
                        data = member.read(CHUNK)
                        if not data:
                            break
                        total += len(data)
                        if total > LIMIT:
                            raise ValueError('the report files unpack to more than %d bytes in all (at %s)'
                                             % (LIMIT, info.filename))
                        out.write(data)
    except Exception as e:  # any failure to read the zip fails closed
        for path in written:
            try:
                os.remove(path)
            except OSError:
                pass
        finish(['the report zip %s does not unpack: %s' % (ascii(src), ascii(str(e)))])
    print('UNZIPPED %s' % (', '.join(sorted(seen)) or 'nothing'))
    finish([])


if __name__ == '__main__':
    main(sys.argv)
