# Native libraries of the app, built from source.
#
# Each of the five is either a git submodule under third_party/ (pinned to the version the app
# ships), a source archive fetched by its scripts/fetch-*.sh, or our own C source in
# app/src/main/cpp.  The build is keyed by the source revision: a library that is already in
# jniLibs and was built from the current tree is not rebuilt; a moved submodule or an edited
# source file is what makes it rebuild.  The binaries are never committed — the build puts them
# where the Gradle build expects them:
#
#   make            — all five libraries into app/src/main/jniLibs/arm64-v8a
#   make clean      — drop the built libraries and their state
#
# Requirements: Go (the toolchain Go asks for is downloaded automatically), the Android NDK in
# $ANDROID_HOME/ndk or $ANDROID_NDK_HOME (xray, mieru and sing-box are built with cgo so DNS works
# on Android, fdpass is C), and ninja + pkg-config + ccache for naive.

SHELL := /bin/sh
ROOT  := $(abspath $(dir $(lastword $(MAKEFILE_LIST))))
JNI   := $(ROOT)/app/src/main/jniLibs/arm64-v8a
STATE := $(ROOT)/build/native

# Go's resolver on Android needs cgo: without it the kernel (and mieru) get a pure-Go resolver
# that reads /etc/resolv.conf, which Android does not have — names simply fail to resolve and
# VLESS links by hostname never connect. So the NDK clang is the CC here, exactly as in the
# upstream android releases.
SDK   := $(or $(ANDROID_HOME),$(ANDROID_SDK_ROOT))
NDK   := $(or $(ANDROID_NDK_HOME),$(lastword $(sort $(wildcard $(SDK)/ndk/*))))
CLANG := $(firstword $(wildcard $(NDK)/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android33-clang))

# A source tree is "the same" when its commit and its dirty state are the same.
dirty = $(shell git -C $(ROOT)/$(1) status --porcelain --untracked-files=no 2>/dev/null | sha256sum | cut -c1-12)
xray_rev   := $(shell git -C $(ROOT)/third_party/xray-core rev-parse --short HEAD 2>/dev/null)-$(call dirty,third_party/xray-core)
mieru_rev  := $(shell git -C $(ROOT)/third_party/mieru rev-parse --short HEAD 2>/dev/null)-$(call dirty,third_party/mieru)
naive_rev  := $(shell git -C $(ROOT)/third_party/naiveproxy rev-parse --short HEAD 2>/dev/null)-$(call dirty,third_party/naiveproxy)
fdpass_rev := $(shell cat $(ROOT)/app/src/main/cpp/fdpass.c 2>/dev/null | sha256sum | cut -c1-12)
SINGBOX_VERSION := 1.14.10
BYEDPI_COMMIT := 97bdf6b4735ae0d004bed76aee4af0372cd55ab7
awgsocks_rev := $(shell cat $(ROOT)/third_party/awgsocks/main.go $(ROOT)/third_party/awgsocks/go.mod 2>/dev/null | sha256sum | cut -c1-12)

XRAY_STAMP   := $(STATE)/libxray-$(xray_rev).stamp
MIERU_STAMP  := $(STATE)/libmieru-$(mieru_rev).stamp
NAIVE_STAMP  := $(STATE)/libnaive-$(naive_rev).stamp
FDPASS_STAMP := $(STATE)/libfdpass-$(fdpass_rev).stamp
SINGBOX_STAMP := $(STATE)/libsingbox-$(SINGBOX_VERSION).stamp
BYEDPI_STAMP := $(STATE)/libbyedpi-$(BYEDPI_COMMIT).stamp
AWGSOCKS_STAMP := $(STATE)/libawgsocks-$(awgsocks_rev).stamp

.PHONY: all clean libs xray mieru naive fdpass singbox awgsocks byedpi
all: libs

libs: xray mieru naive fdpass singbox awgsocks byedpi
xray: $(XRAY_STAMP)
mieru: $(MIERU_STAMP)
naive: $(NAIVE_STAMP)
fdpass: $(FDPASS_STAMP)
singbox: $(SINGBOX_STAMP)
awgsocks: $(AWGSOCKS_STAMP)
byedpi: $(BYEDPI_STAMP)

$(XRAY_STAMP):
	@[ -d $(ROOT)/third_party/xray-core ] || { echo "нет third_party/xray-core: git submodule update --init --depth 1"; exit 1; }
	@mkdir -p $(JNI) $(STATE)
	@[ -n "$(CLANG)" ] && [ -x "$(CLANG)" ] || { echo "нужен Android NDK (ANDROID_NDK_HOME или \$$ANDROID_HOME/ndk) с aarch64-linux-android33-clang" >&2; exit 1; }
	cd $(ROOT)/third_party/xray-core && \
		GOOS=android GOARCH=arm64 CGO_ENABLED=1 CC="$(CLANG)" go build -trimpath -buildvcs=false \
			-gcflags="all=-l=4" \
			-ldflags="-s -w -buildid= -checklinkname=0 -extldflags=-Wl,--pack-dyn-relocs=android" \
			-o $(JNI)/libxray.so ./main
	@touch $@

$(MIERU_STAMP):
	@[ -d $(ROOT)/third_party/mieru ] || { echo "нет third_party/mieru: git submodule update --init --depth 1"; exit 1; }
	@mkdir -p $(JNI) $(STATE)
	@[ -n "$(CLANG)" ] && [ -x "$(CLANG)" ] || { echo "нужен Android NDK (ANDROID_NDK_HOME или \$$ANDROID_HOME/ndk) с aarch64-linux-android33-clang" >&2; exit 1; }
	cd $(ROOT)/third_party/mieru && \
		GOOS=android GOARCH=arm64 CGO_ENABLED=1 CC="$(CLANG)" go build -trimpath -buildvcs=false \
			-ldflags="-s -w" -o $(JNI)/libmieru.so ./cmd/mieru
	@touch $@

# naiveproxy's own build.sh wipes out/ and rebuilds from scratch, so the checkout that was just
# built carries its revision in a file: a plain `make` only copies the result, and anything else
# starts the long build.
NAIVE_OUT    := $(ROOT)/third_party/naiveproxy/src/out/Release/naive
NAIVE_REVFILE := $(ROOT)/third_party/naiveproxy/src/out/Release/.naive-rev

$(NAIVE_STAMP):
	@[ -d $(ROOT)/third_party/naiveproxy ] || { echo "нет third_party/naiveproxy: git submodule update --init --depth 1"; exit 1; }
	@mkdir -p $(JNI) $(STATE)
	@if [ -x $(NAIVE_OUT) ] && [ "$$(cat $(NAIVE_REVFILE) 2>/dev/null)" = "$(naive_rev)" ]; then \
		cp $(NAIVE_OUT) $(JNI)/libnaive.so && echo "naive: готовый out/Release/naive скопирован"; \
	else \
		cd $(ROOT)/third_party/naiveproxy/src && \
		EXTRA_FLAGS='target_cpu="arm64" target_os="android"' ./get-clang.sh && \
		EXTRA_FLAGS='target_cpu="arm64" target_os="android"' ./build.sh && \
		echo "$(naive_rev)" > $(NAIVE_REVFILE); \
		cp $(NAIVE_OUT) $(JNI)/libnaive.so; \
	fi
	@touch $@

$(FDPASS_STAMP):
	@mkdir -p $(JNI) $(STATE)
	$(ROOT)/scripts/build-fdpass.sh
	@touch $@

$(SINGBOX_STAMP):
	@mkdir -p $(JNI) $(STATE)
	SINGBOX_VERSION=$(SINGBOX_VERSION) $(ROOT)/scripts/fetch-singbox.sh
	@touch $@

$(AWGSOCKS_STAMP):
	@mkdir -p $(JNI) $(STATE)
	$(ROOT)/scripts/fetch-awgsocks.sh
	@touch $@

$(BYEDPI_STAMP):
	@mkdir -p $(JNI) $(STATE)
	$(ROOT)/scripts/fetch-byedpi.sh
	@touch $@

clean:
	rm -rf $(STATE)
	rm -f $(JNI)/libxray.so $(JNI)/libmieru.so $(JNI)/libnaive.so $(JNI)/libfdpass.so $(JNI)/libsingbox.so $(JNI)/libawgsocks.so $(JNI)/libbyedpi.so
