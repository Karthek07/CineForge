# small TFLite → ONNX converter for the handful of operations in the MediaPipe face models (float32, NHWC → NCHW inside)
# python tools/eye_models.py: needs the four .tflite files of the mediapipe 0.10.21 wheel in m/, writes eye_*.onnx (kept in app/src/main/assets/eye)
import sys,numpy as np,onnx,tflite
from onnx import helper as H,numpy_helper as N,TensorProto as T
from ai_edge_litert.interpreter import Interpreter,OpResolverType
def conv(src,dst,name):
    it=Interpreter(src,experimental_preserve_all_tensors=True,experimental_op_resolver_type=OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES); it.allocate_tensors()
    for d in it.get_input_details(): it.set_tensor(d['index'],np.random.rand(*d['shape']).astype(np.float32))
    it.invoke()
    m=tflite.Model.GetRootAsModel(open(src,'rb').read(),0); g=m.Subgraphs(0); names={v:k for k,v in vars(tflite.BuiltinOperator).items() if isinstance(v,int)}
    def code(o): c=m.OperatorCodes(o.OpcodeIndex()); return names[max(c.BuiltinCode(),c.DeprecatedBuiltinCode())]
    nodes=[];init=[];const={};shp=lambda i:[int(x) for x in g.Tensors(i).ShapeAsNumpy()] if g.Tensors(i).ShapeLength() else []
    for i in range(g.TensorsLength()):
        b=m.Buffers(g.Tensors(i).Buffer())
        if b and b.DataLength()>0 and g.Tensors(i).Sparsity() is None: const[i]=it.get_tensor(i)
    for k in range(g.OperatorsLength()):       # constants that are packed (half floats, sparse)
        o=g.Operators(k)
        if code(o) in('DEQUANTIZE','DENSIFY'): const[o.Outputs(0)]=it.get_tensor(o.Outputs(0)).astype(np.float32)
    done={}
    def nm(i): return f't{i}'
    def add_c(a,n): 
        if n not in done: done[n]=1; init.append(N.from_array(np.ascontiguousarray(a),n))
        return n
    def act(a,out):
        if a==0: return None
        return {1:'Relu',3:'Relu6'}[a]
    def emit(op,i,o,**k): nodes.append(H.make_node(op,i,o,**k))
    four=lambda i:len(shp(i))==4
    ins=[g.Inputs(i) for i in range(g.InputsLength())]; outs=[g.Outputs(i) for i in range(g.OutputsLength())]
    for i in ins: emit('Transpose',['input'],[nm(i)],perm=[0,3,1,2])
    def val(i):   # a value in NCHW, constants included
        if i in const: a=const[i]; return add_c(a.transpose(0,3,1,2) if a.ndim==4 else a,nm(i)+'c')
        return nm(i)
    def finish(a,o):
        if a==0: return nm(o),None
        return nm(o)+'_',a
    def close(r,a,o):
        if a==1: emit('Relu',[r],[nm(o)])
        elif a==3: emit('Clip',[r,add_c(np.float32(0),'z0'),add_c(np.float32(6),'z6')],[nm(o)])
    def same(i,k,s,d):   # SAME padding of TFLite
        p=[]
        for q in(0,1): e=(k[q]-1)*d[q]+1; L=i[q]; n=-(-L//s[q]); t=max((n-1)*s[q]+e-L,0); p.append((t//2,t-t//2))
        return [p[0][0],p[1][0],p[0][1],p[1][1]]
    for k in range(g.OperatorsLength()):
        o=g.Operators(k); c=code(o); I=[o.Inputs(i) for i in range(o.InputsLength())]; O=o.Outputs(0); op=o.BuiltinOptions()
        def opt(t): x=t(); x.Init(op.Bytes,op.Pos); return x
        if c in('DEQUANTIZE','DENSIFY'): continue
        if c in('CONV_2D','DEPTHWISE_CONV_2D'):
            x=opt(tflite.Conv2DOptions if c=='CONV_2D' else tflite.DepthwiseConv2DOptions); w=const[I[1]]; dw=c!='CONV_2D'; s=[x.StrideH(),x.StrideW()]; d=[x.DilationHFactor(),x.DilationWFactor()]
            w=w.transpose(3,0,1,2) if dw else w.transpose(0,3,1,2); ks=list(w.shape[2:]); inp=shp(I[0]); pad=same(inp[1:3],ks,s,d) if x.Padding()==0 else [0]*4; r,a=finish(x.FusedActivationFunction(),O); L=[val(I[0]),add_c(w,nm(I[1])+'w')]
            if len(I)>2 and I[2]>=0: L.append(add_c(const[I[2]],nm(I[2])+'b'))
            emit('Conv',L,[r],kernel_shape=ks,strides=s,dilations=d,pads=pad,group=inp[3] if dw else 1); close(r,a,O)
        elif c=='PRELU': a=const[I[1]]; emit('PRelu',[val(I[0]),add_c(a.reshape(a.shape[-1],1,1),nm(I[1])+'p')],[nm(O)])
        elif c=='RELU': emit('Relu',[val(I[0])],[nm(O)])
        elif c=='ADD': r,a=finish(opt(tflite.AddOptions).FusedActivationFunction(),O); emit('Add',[val(I[0]),val(I[1])],[r]); close(r,a,O)
        elif c=='MAX_POOL_2D': x=opt(tflite.Pool2DOptions); ks=[x.FilterHeight(),x.FilterWidth()]; s=[x.StrideH(),x.StrideW()]; emit('MaxPool',[val(I[0])],[nm(O)],kernel_shape=ks,strides=s,pads=same(shp(I[0])[1:3],ks,s,[1,1]) if x.Padding()==0 else [0]*4)
        elif c=='PAD': p=const[I[1]]; p=p[[0,3,1,2]]; emit('Pad',[val(I[0]),add_c(np.concatenate([p[:,0],p[:,1]]).astype(np.int64),nm(I[1])+'q')],[nm(O)])
        elif c=='RESIZE_BILINEAR': x=opt(tflite.ResizeBilinearOptions); z=shp(O); emit('Resize',[val(I[0]),'','',add_c(np.array([z[0],z[3],z[1],z[2]],np.int64),nm(O)+'s')],[nm(O)],mode='linear',coordinate_transformation_mode='half_pixel' if x.HalfPixelCenters() else ('align_corners' if x.AlignCorners() else 'asymmetric'))
        elif c=='DEPTH_TO_SPACE': emit('DepthToSpace',[val(I[0])],[nm(O)],blocksize=opt(tflite.DepthToSpaceOptions).BlockSize(),mode='DCR')
        elif c=='RESHAPE':
            a=val(I[0])
            if four(I[0]): emit('Transpose',[a],[nm(O)+'h'],perm=[0,2,3,1]); a=nm(O)+'h'
            emit('Reshape',[a,add_c(np.array(shp(O),np.int64),nm(O)+'s')],[nm(O)])
        elif c=='CONCATENATION': ax=opt(tflite.ConcatenationOptions).Axis(); emit('Concat',[val(i) for i in I],[nm(O)],axis={0:0,3:1,1:2,2:3}[ax] if four(O) else ax)
        else: raise SystemExit('no '+c)
    out=[]
    for j,i in enumerate(outs): emit('Reshape',[nm(i),add_c(np.array([-1],np.int64),'flat')],[f'out{j}']); out.append(H.make_tensor_value_info(f'out{j}',T.FLOAT,[int(np.prod(shp(i)))]))
    G=H.make_graph(nodes,name,[H.make_tensor_value_info('input',T.FLOAT,shp(ins[0]))],out,init); M=H.make_model(G,opset_imports=[H.make_opsetid('',13)]); M.ir_version=8; onnx.checker.check_model(M)
    import onnxsim; M,ok=onnxsim.simplify(M); assert ok; M.doc_string='Converted from MediaPipe ('+name+'), Copyright The MediaPipe Authors, Apache License 2.0'
    onnx.save(M,dst)
    import onnxruntime as R; s=R.InferenceSession(dst); e=0
    for _ in range(5):
        x=np.random.rand(*shp(ins[0])).astype(np.float32); it.set_tensor(it.get_input_details()[0]['index'],x); it.invoke(); q=s.run(None,{'input':x})
        for a,d in zip(q,it.get_output_details()): b=it.get_tensor(d['index']).ravel(); e=max(e,float(np.abs(a-b).max()/(np.abs(b).max()+1e-9)))
    import os; print(name,'largest difference to the original',e,os.path.getsize(dst),[x.name+str(x.shape) for x in s.get_outputs()],{n.op_type for n in M.graph.node})
for a,b in(('iris_landmark','eye_iris'),('face_landmark','eye_face'),('face_detection_short_range','eye_find'),('face_detection_full_range_sparse','eye_find_far')): conv(f'm/{a}.tflite',f'm/{b}.onnx',a)
