import torch, urllib.request
from torch import nn
from torch.nn import functional as F
URL="https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/"
class Net(nn.Module):
    def __init__(s):
        super().__init__()
        b=[nn.Conv2d(3,64,3,1,1),nn.PReLU(64)]
        for _ in range(32): b+=[nn.Conv2d(64,64,3,1,1),nn.PReLU(64)]
        s.body=nn.ModuleList(b+[nn.Conv2d(64,48,3,1,1)])
    def forward(s,x):
        o=x
        for l in s.body: o=l(o)
        return F.pixel_shuffle(o,4)+F.interpolate(x,scale_factor=4,mode="nearest")
def load(n):
    urllib.request.urlretrieve(URL+n,n)
    return torch.load(n,map_location="cpu",weights_only=True)["params"]
a,b=load("realesr-general-x4v3.pth"),load("realesr-general-wdn-x4v3.pth")
net=Net(); net.load_state_dict({k:(a[k]+b[k])/2 for k in a}); net.eval()
torch.onnx.export(net,torch.zeros(1,3,128,128),"app/src/main/assets/sr.onnx",input_names=["x"],output_names=["y"],opset_version=17)
