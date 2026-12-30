# Finds a title's actors in its trickplay frames (faces.go runs this with the Python of media.facesCommand).
# stdin: {"models": folder, "photos": [[id, file]], "frames": [[seconds, file]]}
# stdout: {"<id>": [seconds, ...]}: the frames each person was recognised in.
#
# A face is compared with the cast's photos only. One clear match in the video then stands for the person as they
# look in it, and names the same face in other frames. Someone never seen clearly isn't named at all.
import json, os, sys

import cv2
import numpy as np

MATCH = 0.363       # the model's own threshold for the same person (cosine)
CLEAR, MARGIN = 0.42, 0.1  # a clear match: this close to a photo, and this much closer than to anyone else's
SAME, SURE = 0.5, 0.6      # a face like one named already; so like it that it names others in turn
SMALL = 0.045       # faces narrower than this share of the frame are too coarse to compare

job = json.load(sys.stdin)
cv2.setNumThreads(2)
detector = cv2.FaceDetectorYN.create(os.path.join(job["models"], "yunet.onnx"), "", (320, 320), 0.7, 0.3, 500)
recognizer = cv2.FaceRecognizerSF.create(os.path.join(job["models"], "sface.onnx"), "")


def read(path):
    try:
        return cv2.imdecode(np.fromfile(path, np.uint8), cv2.IMREAD_COLOR)  # (imread can't open every name on Windows)
    except (OSError, cv2.error):
        return None


def faces(path, scale):
    image = read(path)
    if image is None:
        return []
    image = cv2.resize(image, None, fx=scale, fy=scale, interpolation=cv2.INTER_CUBIC)
    width = image.shape[1]
    detector.setInputSize((width, image.shape[0]))
    found = detector.detect(image)[1]
    out = []
    for face in found if found is not None else []:
        v = recognizer.feature(recognizer.alignCrop(image, face)).flatten()
        out.append((float(face[2]) / width, v / np.linalg.norm(v)))
    return out


ids, refs = [], []
for person, path in job["photos"]:
    found = faces(path, 2)
    if found:
        ids.append(person)
        refs.append(max(found, key=lambda f: f[0])[1])

times, seen = [], []
if refs:
    for at, path in job["frames"]:
        for width, v in faces(path, 3):
            if width >= SMALL:
                times.append(at)
                seen.append(v)

out = {}
if seen:
    seen = np.array(seen)
    scores = seen @ np.array(refs).T
    best, top = scores.argmax(1), scores.max(1)
    second = np.sort(scores, 1)[:, -2] if len(refs) > 1 else np.zeros(len(seen))
    clear = np.where((top > CLEAR) & (top - second > MARGIN), best, -1)
    known = set(clear[clear >= 0].tolist())
    name = np.array([b if t > MATCH and b in known else -1 for b, t in zip(best.tolist(), top.tolist())])
    for _ in range(2):
        named = np.where(clear >= 0)[0]
        if not len(named):
            break
        like = seen @ seen[named].T
        like[named, np.arange(len(named))] = -1
        who, how = clear[named[like.argmax(1)]], like.max(1)
        name = np.where((name < 0) & (how > SAME), who, name)
        clear = np.where((clear < 0) & (how > SURE), who, clear)
    for at, n in zip(times, name.tolist()):
        if n >= 0:
            out.setdefault(str(ids[n]), set()).add(at)
json.dump({person: sorted(at) for person, at in out.items()}, sys.stdout)
