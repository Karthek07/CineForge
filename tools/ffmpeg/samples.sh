#!/bin/bash
# Small files of many kinds for the format test (made with the computer's own ffmpeg). samples.sh <folder>
O=$1; mkdir -p "$O"; F="ffmpeg -y -loglevel error -nostdin"
V="-f lavfi -i testsrc2=s=640x360:r=25:d=2"; A="-f lavfi -i sine=f=440:d=2:r=48000"
m() { n=$1; shift; $F "$@" "$O/$n" || { echo "sample $n couldn't be made"; rm -f "$O/$n"; }; }
# --- video
m ref.mp4 $V $A -c:v libx264 -pix_fmt yuv420p -crf 12 -c:a aac
m xvid.avi $V $A -c:v mpeg4 -vtag XVID -q:v 4 -c:a libmp3lame
m mjpeg.avi $V $A -c:v mjpeg -q:v 3 -pix_fmt yuvj422p -c:a pcm_s16le
m h264.avi $V $A -c:v libx264 -bf 2 -pix_fmt yuv420p -c:a ac3
m wmv2.wmv $V $A -c:v wmv2 -b:v 2M -c:a wmav2
m wmv1.asf $V -c:v wmv1 -b:v 2M -an
m old.flv $V -f lavfi -i sine=f=440:d=2:r=44100 -c:v flv -b:v 2M -c:a libmp3lame -ar 44100
m h264.flv $V $A -c:v libx264 -pix_fmt yuv420p -c:a aac -ar 44100
m mpeg1.mpg -f lavfi -i testsrc2=s=352x288:r=25:d=2 $A -c:v mpeg1video -c:a mp2
m dvd.vob -f lavfi -i testsrc2=s=720x576:r=50:d=2 $A -vf "interlace,setsar=64/45" -flags +ilme+ildct -c:v mpeg2video -b:v 5M -r 25 -c:a ac3 -f vob
m camera.mts -f lavfi -i testsrc2=s=1280x720:r=50:d=2 $A -c:v libx264 -pix_fmt yuv420p -c:a ac3 -f mpegts
m broadcast.mxf -f lavfi -i testsrc2=s=1280x720:r=25:d=2 $A -c:v dnxhd -b:v 90M -pix_fmt yuv422p -c:a pcm_s16le
m dnxhr.mov -f lavfi -i testsrc2=s=960x540:r=24:d=2 $A -c:v dnxhd -profile:v dnxhr_hqx -pix_fmt yuv422p10le -c:a pcm_s16le
m cineform.mov -f lavfi -i testsrc2=s=960x544:r=24:d=2 -c:v cfhd -pix_fmt yuv422p10le
m quicktime.mov $V -c:v qtrle
m photojpeg.mov $V $A -c:v mjpeg -q:v 3 -pix_fmt yuvj420p -c:a pcm_s16le
m theora.ogv $V $A -c:v libtheora -q:v 7 -c:a libvorbis
m real.rm -f lavfi -i testsrc2=s=352x288:r=25:d=2 -c:v rv20 -b:v 1M -an
m lossless.mkv $V $A -c:v ffv1 -c:a flac
m dts.mkv $V $A -c:v libx264 -pix_fmt yuv420p -c:a dca -strict -2
m pro422.mp4 $V $A -c:v libx264 -profile:v high422 -pix_fmt yuv422p10le -c:a aac
m turned.avi -f lavfi -i testsrc2=s=360x640:r=30000/1001:d=2 -c:v mpeg4 -q:v 4
m dv.dv -f lavfi -i testsrc2=s=720x576:r=25:d=1 -c:v dvvideo -pix_fmt yuv420p -aspect 16:9 -an
m tiny.avi -f lavfi -i testsrc2=s=96x64:r=15:d=2 -c:v cinepak
m moving.gif -f lavfi -i testsrc2=s=320x180:r=10:d=2
head -c 60000 "$O/xvid.avi" > "$O/cut.avi"; head -c 50000 /dev/urandom > "$O/broken.avi"
# --- photos
P="-f lavfi -i testsrc2=s=1200x800:d=1 -frames:v 1 -update 1"
m photo.tif $P -pix_fmt rgb24; m deep.tiff $P -pix_fmt rgb48le -compression_algo lzw; m photo.tga $P; m photo.jp2 $P; m photo.exr $P -pix_fmt gbrpf32le; m photo.dpx $P; m photo.pcx $P; m photo.qoi $P; m photo.ppm $P; m photo.sgi $P; m photo.jls $P
convert -size 1200x800 gradient:red-blue "$O/layers.psd" 2>/dev/null || python3 - "$O/layers.psd" <<'P'
import struct,sys
w,h=1200,800
d=b'8BPS'+struct.pack('>H6xHIIHH',1,3,h,w,8,3)+struct.pack('>III',0,0,0)+struct.pack('>H',0)
for c in range(3): d+=b''.join(bytes((x*255//w if c==0 else y*255//h if c==1 else 128) for x in range(w)) for y in range(h))
open(sys.argv[1],'wb').write(d)
P
# a camera raw: a small list of facts (turned by 90 degrees), noise, and the finished JPEG inside
$F $P -q:v 2 "$O/in.jpg" && python3 - "$O" <<'P'
import struct,sys,os
o=sys.argv[1]; j=open(o+'/in.jpg','rb').read(); t=b'II*\0'+struct.pack('<IHHHIHHI',8,1,0x112,3,1,6,0,0)
open(o+'/camera.cr3','wb').write(b'\0\0\0\x18ftypcrx \0\0\0\1crx isom'+struct.pack('>I',8+len(t))+b'CMT1'+t+b'\0'*5000+j+b'\0'*9000); os.remove(o+'/in.jpg')
P
ls "$O" | tr '\n' ' '; du -sh "$O"
