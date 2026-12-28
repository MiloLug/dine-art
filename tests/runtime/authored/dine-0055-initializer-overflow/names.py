# SPDX-License-Identifier: MIT
"""names.py <jar>...: Java source of the names of the jars' classes that have a static initializer."""
import re
import subprocess
import sys

names = []
for jar in sys.argv[1:]:
    dump = subprocess.run(["dexdump", jar], capture_output=True, check=True).stdout.decode("utf-8", "replace")
    for line in dump.splitlines():
        if match := re.match(r"  Class descriptor  : 'L(.*);'", line):
            owner = match[1].replace("/", ".")
        elif re.match(r"\s+name\s+: '<clinit>'", line):
            names.append(owner)
print("// Made by names.py.\nclass Names {\n    static final String[] ALL = {")
print("".join(f'        "{name}",\n' for name in dict.fromkeys(names)) + "    };\n}")
