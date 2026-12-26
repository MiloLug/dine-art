# SPDX-License-Identifier: MIT
"""scan.py <jar>...: the classes whose static initializers may call into an app's code.

Follows each <clinit> through the dex call graph as far as a method that runs code an app can have
installed. A virtual call goes to the classes the walk has seen made, and to the only implementation
where there is one, so the result has too many classes rather than too few. Initializers of other
classes on the way count for those classes."""
import re
import subprocess
import sys
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor

CLINIT = "<clinit>()V"
ABSTRACT, INTERFACE = 0x400, 0x200

# Where an app's object or class may take over: class loaders, reflection by name, services,
# providers, log handlers, URL handlers, resource bundles.
SINKS = [re.compile(p) for p in (
    r"java/lang/Thread\.(getContextClassLoader|<init>|init|init2)\(",
    r"java/lang/Class\.(forName|classForName|newInstance|getResource|getResourceAsStream)\(",
    r"java/lang/ClassLoader\.(loadClass|get\w*Resource\w*)\(",
    r"java/lang/reflect/(Constructor|Method)\.(newInstance|newInstance0|invoke)\(",
    r"java/lang/reflect/Proxy\.newProxyInstance\(",
    r"java/util/ServiceLoader\.",
    r"java/net/URL\.(getURLStreamHandler|setURL)\(",
    r"java/security/(Security\.|Provider\.getService|SecureRandom\.(<init>|next)|\w+\.getInstance\()",
    r"javax/(crypto|net)/.*\.getInstance\(",
    r"sun/security/jca/",
    r"java/util/logging/Log(ger|Manager)\.",
    r"java/util/TimeZone\.(getDefault|getDefaultRef|setDefault)\(",
    r"android/icu/util/TimeZone\.getDefault\(",
    r"android/icu/impl/ClassLoaderUtil\.",
    r"java/util/ResourceBundle\.getBundle",
)]

# Calls that nearly every class overrides say nothing about where they go.
ANY_OBJECT = {"equals(Ljava/lang/Object;)Z", "hashCode()I", "toString()Ljava/lang/String;",
              "compareTo(Ljava/lang/Object;)I", "compare(Ljava/lang/Object;Ljava/lang/Object;)I"}
ANY_OBJECT_TYPES = {"Ljava/lang/Object;", "Ljava/lang/Comparable;", "Ljava/util/Comparator;"}

INVOKE = re.compile(r"\|[0-9a-f]{4}: invoke-(static|direct|super|virtual|interface)\S* \{.*?\}, "
                    r"(\[*L[^;]+;|\[+.)\.([^:]+):(\(.*?\)\S+)")
NEW = re.compile(r"\|[0-9a-f]{4}: new-instance \w+, (L[^;]+;)")
NAME, ACCESS = re.compile(r"\s+name\s+: '(.*)'"), re.compile(r"\s+access\s+: 0x(\w+)")


class Class:
    def __init__(self, name):
        self.name, self.access, self.super, self.interfaces = name, 0, None, []
        self.methods, self.calls = {}, {}


def parse(jar):
    classes, cls, part, name, type_, calls = [], None, None, None, None, None
    text = subprocess.run(["dexdump", "-d", jar], capture_output=True, check=True).stdout
    for line in text.decode("utf-8", "replace").splitlines():
        if "|" in line:
            if calls is None:
                continue
            if m := INVOKE.search(line):
                calls.append((m[1], m[2], m[3] + m[4]))
            elif m := NEW.search(line):
                calls.append(("new", m[1], None))
        elif line.startswith("  Class descriptor"):
            cls = Class(line.split("'")[1])
            classes.append(cls)
            part = None
        elif line.startswith("  Access flags"):
            cls.access = int(line.split(":")[1].split()[0], 16)
        elif line.startswith("  Superclass"):
            cls.super = line.split("'")[1]
        elif line.startswith("  ") and line[2] != " ":
            part = line.split("-")[0].strip()
        elif part == "Interfaces" and "'" in line:
            cls.interfaces.append(line.split("'")[1])
        elif m := NAME.match(line):
            name = m[1]
        elif line.lstrip().startswith("type "):
            type_ = line.split("'")[1]
        elif m := ACCESS.match(line):
            if part in ("Direct methods", "Virtual methods"):
                cls.methods[name + type_] = int(m[1], 16)
                calls = cls.calls[name + type_] = []
    return classes


class Graph:
    def __init__(self, jars):
        self.classes, self.below = {}, defaultdict(list)
        with ThreadPoolExecutor() as pool:
            for cls in (c for part in pool.map(parse, jars) for c in part):
                self.classes.setdefault(cls.name, cls)
        for cls in self.classes.values():
            for above in [cls.super, *cls.interfaces]:
                self.below[above].append(cls.name)
        self._subclasses, self._resolved = {}, {}

    def supers(self, name):
        while name in self.classes:
            yield self.classes[name]
            name = self.classes[name].super

    def interfaces(self, name):
        todo = [i for c in self.supers(name) for i in c.interfaces]
        seen = {}
        while todo:
            i = todo.pop(0)
            if i in self.classes and i not in seen:
                seen[i] = self.classes[i]
                todo += self.classes[i].interfaces
        return seen.values()

    def subclasses(self, name):
        if name not in self._subclasses:
            seen, todo = set(), [name]
            while todo:
                if (n := todo.pop()) not in seen:
                    seen.add(n)
                    todo += self.below[n]
            self._subclasses[name] = seen
        return self._subclasses[name]

    def resolve(self, name, method):
        key = name, method
        if key not in self._resolved:
            found = next((c for c in self.supers(name) if method in c.methods), None)
            if found is None or found.methods[method] & ABSTRACT:
                found = next((i for i in self.interfaces(name)
                              if method in i.methods and not i.methods[method] & ABSTRACT), found)
            self._resolved[key] = (found.name, method) if found else key
        return self._resolved[key]

    def reaches_a_sink(self, root):
        seen, todo, made, virtual = set(), [(root, CLINIT)], set(), {}

        def target(node):
            if node not in seen:
                seen.add(node)
                todo.append(node)

        while todo:
            node = todo.pop()
            if node[1] != CLINIT and any(s.match(node[0][1:-1] + "." + node[1]) for s in SINKS):
                return True
            cls = self.classes.get(node[0])
            for kind, name, member in cls.calls.get(node[1], ()) if cls else ():
                if kind == "new":
                    if name not in made:
                        made.add(name)
                        for (type_, method) in virtual:
                            if name in self.subclasses(type_):
                                target(self.resolve(name, method))
                elif kind in ("static", "direct", "super"):
                    target(self.resolve(name, member))
                else:
                    type_ = name if name[0] == "L" else "Ljava/lang/Object;"
                    if (type_, member) in virtual or (member in ANY_OBJECT and type_ in ANY_OBJECT_TYPES):
                        continue
                    virtual[type_, member] = True
                    below = self.subclasses(type_)
                    for m in made & below:
                        target(self.resolve(m, member))
                    concrete = {self.resolve(b, member) for b in below
                                if b in self.classes and not self.classes[b].access & (ABSTRACT | INTERFACE)}
                    if len(concrete) <= 1:
                        for c in concrete:
                            target(c)
                    target(self.resolve(type_, member))
        return False


graph = Graph(sys.argv[1:])
for name in sorted(graph.classes):
    if CLINIT in graph.classes[name].methods and graph.reaches_a_sink(name):
        print(name[1:-1].replace("/", "."))
