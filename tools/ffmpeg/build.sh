#!/bin/bash
# Builds the converter's FFmpeg (unchanged source, LGPL 2.1 or later: no GPL and no nonfree parts) for the phone and the emulator.
# Only reading is complete (every built-in decoder and file kind); for writing just what MediaConvert.kt needs.
set -e
V=${FFMPEG:-n9.0.3}; OUT=${1:-$PWD/out}; NDK=${ANDROID_NDK_LATEST_HOME:-$ANDROID_NDK_HOME}; T=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
echo "NDK $NDK"; [ -d ffmpeg-src ] || git clone -q --depth 1 -b "$V" https://github.com/FFmpeg/FFmpeg.git ffmpeg-src
for A in arm64-v8a x86_64; do
  [ $A = arm64-v8a ] && { ARCH=aarch64; CC=aarch64-linux-android29-clang; } || { ARCH=x86_64; CC=x86_64-linux-android29-clang; }
  rm -rf b_$A; mkdir b_$A; cd b_$A
  ../ffmpeg-src/configure --prefix="$PWD/i" --target-os=android --arch=$ARCH --enable-cross-compile --cc=$T/$CC --cxx=$T/$CC++ --ar=$T/llvm-ar --nm=$T/llvm-nm --ranlib=$T/llvm-ranlib --strip=$T/llvm-strip \
    --enable-shared --disable-static --enable-pic --disable-doc --disable-debug --disable-autodetect --enable-zlib --disable-programs --enable-ffmpeg --enable-ffprobe \
    --disable-avdevice --disable-devices --disable-hwaccels --disable-encoders --disable-muxers --disable-protocols --disable-filters \
    --enable-encoder=rawvideo,wrapped_avframe,aac,pcm_s16le,png,mjpeg --enable-muxer=rawvideo,yuv4mpegpipe,mp4,ipod,mov,image2,image2pipe,null,wav \
    --enable-protocol=file,pipe,http,tcp \
    --enable-filter=scale,format,null,anull,aformat,aresample,bwdif,transpose,hflip,vflip,rotate,setsar,setparams,fps,crop,trim,atrim,setpts,asetpts,tonemap \
    --extra-cflags="-O2" --extra-ldflags="-Wl,-z,max-page-size=16384" > conf.log 2>&1 || { tail -40 conf.log ffbuild/config.log; exit 1; }
  grep -i "^License" conf.log
  make -j$(nproc) > make.log 2>&1 || { tail -40 make.log; exit 1; }; make install >> make.log 2>&1
  D=$OUT/$A; mkdir -p $D; cp i/lib/lib*.so $D/; cp i/bin/ffmpeg $D/libffmpeg.so; cp i/bin/ffprobe $D/libffprobe.so; $T/llvm-strip --strip-unneeded $D/*.so
  for f in $D/*.so; do $T/llvm-readelf -l $f | awk '/LOAD/{print $NF}' | sort -u | tr '\n' ' '; ls -l $f | awk '{print $5,$9}'; done; $T/llvm-readelf -d $D/libffmpeg.so | grep NEEDED
  cd ..
done
cp ffmpeg-src/COPYING.LGPLv2.1 $OUT/
