# Apply only to the Baileys 6.7.24 media module bundled with 0.1.15.
def patch_media(src):
    edits=[
        ("import { Readable, Transform } from 'stream';", "import { Readable, Transform } from 'stream';\nimport { finished } from 'node:stream/promises';"),
        ('    let fileLength = 0;\n    const aes', '    const writes = Promise.all([finished(encFileWriteStream), ...(originalFileStream ? [finished(originalFileStream)] : [])]);\n    void writes.catch(() => {});\n    let fileLength = 0;\n    const aes'),
        ('        originalFileStream?.end?.();\n        stream.destroy();', '        originalFileStream?.end?.();\n        await writes;\n        stream.destroy();'),
    ]
    for before,after in edits:
        assert src.count(before)==1, before
        src=src.replace(before,after)
    return src
