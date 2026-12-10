"""Local original-evidence snapshots and their filesystem inventory."""
import hashlib
import json
import os
from contextlib import contextmanager, nullcontext
from pathlib import Path
import stat


class VerificationError(Exception):
    pass


def require(condition, message):
    if not condition:
        raise VerificationError(message)


@contextmanager
def directory(path):
    """Pin each directory component without following a link, including the final root."""
    path = Path(path).absolute()
    flags = os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW
    fd = os.open("/", flags)
    try:
        for name in path.parts[1:]:
            require(name != "..", f"Invalid directory: {path}")
            child = os.open(name, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


def identity(fd):
    info = os.fstat(fd)
    return [info.st_dev, info.st_ino]


def _raise(error):
    raise error


def inventory(root, *, copy_to=None, members=(), readonly=False):
    """Record directories and file hashes. Copy selected originals from the same open descriptors."""
    entries = {}
    with directory(root) as base:
        root_id = identity(base)
        if readonly:
            require(not os.fstat(base).st_mode & 0o222, f"Writable original snapshot: {root}")
        for parent, dirs, files, fd in os.fwalk(".", dir_fd=base, onerror=_raise):
            for name in dirs:
                rel = (Path(parent) / name).as_posix()
                info = os.stat(name, dir_fd=fd, follow_symlinks=False)
                require(stat.S_ISDIR(info.st_mode), f"Invalid evidence directory: {rel}")
                if readonly:
                    require(not info.st_mode & 0o222, f"Writable original snapshot directory: {rel}")
                entries[rel] = None
                if copy_to and rel in members:
                    (copy_to / rel).mkdir()
            for name in files:
                rel = (Path(parent) / name).as_posix()
                flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
                with os.fdopen(os.open(name, flags, dir_fd=fd), "rb") as source:
                    info = os.fstat(source.fileno())
                    require(stat.S_ISREG(info.st_mode), f"Invalid evidence file: {rel}")
                    if readonly:
                        require(info.st_nlink == 1 and not info.st_mode & 0o222, f"Linked or writable snapshot file: {rel}")
                    digest = hashlib.sha256()
                    dest = (copy_to / rel).open("xb") if copy_to and rel in members else nullcontext()
                    with dest as output:
                        while block := source.read(1024 * 1024):
                            digest.update(block)
                            if output:
                                output.write(block)
                    entries[rel] = digest.hexdigest()
    return entries, root_id


def seal_tree(stage):
    """Make the staged bytes and their directory entries durable before the atomic rename."""
    for _, _, files, fd in os.fwalk(stage, topdown=False, onerror=_raise):
        for name in files:
            with os.fdopen(os.open(name, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=fd), "rb") as file:
                os.fchmod(file.fileno(), 0o400)
                os.fsync(file.fileno())
        os.fchmod(fd, 0o500)
        os.fsync(fd)


CAPTURE = "original-capture.json"


def check_capture(snapshot, version, archive_sha):
    with directory(snapshot) as fd:
        require(set(os.listdir(fd)) == {CAPTURE, "release-evidence"} and not os.fstat(fd).st_mode & 0o222,
                f"Missing capture receipt or writable original snapshot: {snapshot}")
        with os.fdopen(os.open(CAPTURE, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd), "rb") as f:
            info = os.fstat(f.fileno())
            require(stat.S_ISREG(info.st_mode) and not info.st_mode & 0o222 and info.st_nlink == 1
                    and info.st_size <= 4096, "Invalid original capture receipt")
            receipt = f.read(4097)
            require(len(receipt) <= 4096, "Invalid original capture receipt")
            proof = json.loads(receipt)
        require(isinstance(proof, dict), "Invalid original capture receipt")
        source_id = proof.get("sourceIdentity")
        require(isinstance(source_id, list) and len(source_id) == 2 and all(type(n) is int for n in source_id)
                and proof.get("schema") == "test-flow-original-v1" and proof.get("version") == version
                and proof.get("archiveSha256") == archive_sha and proof.get("snapshotIdentity") == identity(fd)
                and proof.get("sourceRoot") == str(snapshot.parent.parent / "release-evidence"),
                "Original capture receipt does not belong to this snapshot")
    with directory(snapshot / "release-evidence") as evidence:
        require(proof.get("evidenceIdentity") == identity(evidence) and proof.get("sourceIdentity") != identity(evidence),
                "Original evidence directory differs from its captured identity")
    return proof["evidenceIdentity"], hashlib.sha256(receipt).hexdigest()
