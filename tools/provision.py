"""Install a device-encrypted Sarvam key in a personal Loomix debug build."""

import argparse
import re
import subprocess
import tempfile
from pathlib import Path

ADB = ["adb", "-d"]
AS_APP = ["run-as", "app.loomix.debug"]


def install(filename, data):
    subprocess.run(
        ADB + ["shell", "-T"] + AS_APP + ["tee", "files/" + filename],
        input=data, stdout=subprocess.DEVNULL, check=True,
    )
    subprocess.run(ADB + ["shell"] + AS_APP + ["chmod", "600", "files/" + filename], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env", type=Path, required=True)
    parser.add_argument("--persona", type=Path, required=True)
    args = parser.parse_args()
    text = args.env.read_text(encoding="utf-8")
    match = re.search(r"""(?m)^[ \t]*(?:export +)?SARVAM_API_KEY[ \t]*=[ \t]*["']?([^\s#'"]+)""", text)
    if not match or len(match[1]) > 190:
        parser.error("Expected a SARVAM_API_KEY in the selected file.")
    persona = args.persona.read_text(encoding="utf-8").strip()
    if not 1 <= len(persona) <= 4000:
        parser.error("Expected 1 to 4000 characters in the persona file.")
    public = subprocess.check_output(ADB + ["exec-out"] + AS_APP + ["cat", "files/device.der"])
    with tempfile.NamedTemporaryFile() as device:
        device.write(public)
        device.flush()
        sealed = subprocess.check_output([
            "openssl", "pkeyutl", "-encrypt", "-pubin", "-keyform", "DER", "-inkey", device.name,
            "-pkeyopt", "rsa_padding_mode:oaep", "-pkeyopt", "rsa_oaep_md:sha256",
            "-pkeyopt", "rsa_mgf1_md:sha1",
        ], input=match[1].encode())
    install("companion.txt", persona.encode())
    install("sarvam.bin", sealed)
    print("Installed. Open Loomix; Sarvam connects when the phone key is present.")


if __name__ == "__main__":
    main()
