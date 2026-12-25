set -u
lscpu | grep "Model name"
gcc -shared -fPIC -O2 -o mask.so mask.c -ldl
for v in 1.22.0 1.32.0; do
  pip install -q --break-system-packages numpy onnxruntime==$v 2>&1 | tail -1
  export LD_PRELOAD=$PWD/mask.so; for _ in 1 2 3; do python3 wake.py x /tmp/$v.npy; done; unset LD_PRELOAD
done
python3 -c "
import numpy as np
a=np.load('/tmp/1.22.0.npy'); b=np.load('/tmp/1.32.0.npy'); print('largest difference', np.abs(a-b).max())"
