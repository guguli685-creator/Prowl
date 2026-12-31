// Prowl mihomo bridge: thin c-shared wrapper around the upstream
// MetaCubeX/mihomo core (GPL-3.0). Loaded only in the :kernel
// process, one kernel at a time (process isolation, see
// Prowl-双内核探针报告). Status/connections/delay go through the
// loopback external-controller API from the Java shell.
package main

/*
#include <stdlib.h>
#include <stdint.h>
typedef int (*prowl_protect_cb)(int32_t fd);
static int prowl_call_protect(prowl_protect_cb cb, int32_t fd) {
    return cb ? cb(fd) : 0;
}
*/
import "C"

import (
	"fmt"
	"net/netip"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"

	"github.com/sirupsen/logrus"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
	"github.com/metacubex/mihomo/tunnel"
)

func main() {}

// protect 确认门闩（吸收 ClashH 结构，自己实现）：
	// 并发上限 128、等槽 1.8 秒超时、代际隔离——
	// 保护失败/超时/代际已变一律不继续拨号，杜绝
	// 未保护 socket 进 TUN 回环。fd 在 Control 回调
	// 内同步 protect，无需 dup。
var protectGen atomic.Int64
var protectSlots = make(chan struct{}, 128)

//export prowl_mihomo_set_protect
func prowl_mihomo_set_protect(cb C.prowl_protect_cb) {
	// CMFA 防回环正路：DefaultSocketHook 在每个出站
	// socket 建连前回调 VpnService.protect(fd)。
	// 旧版未注入，只靠自身包名排除，:kernel 出站
	// 被取消（dial context canceled、DoH 全死）。
	gen := protectGen.Add(1)
	dialer.DefaultSocketHook = func(network, address string,
		conn syscall.RawConn) error {
		select {
		case protectSlots <- struct{}{}:
			defer func() { <-protectSlots }()
		case <-time.After(1800 * time.Millisecond):
			return fmt.Errorf("protect gate timeout")
		}
		if protectGen.Load() != gen {
			return fmt.Errorf("protect gate stale generation")
		}
		var ok bool
		err := conn.Control(func(fd uintptr) {
			ok = C.prowl_call_protect(cb,
				C.int32_t(fd)) != 0
		})
		if err != nil {
			return err
		}
		if !ok {
			return fmt.Errorf("protect fd failed")
		}
		if protectGen.Load() != gen {
			return fmt.Errorf("protect gate stale generation")
		}
		return nil
	}
}

// TUN 直调（吸收 ClashH/CMFA 结构）：绕开 YAML
// parseTun 写死地址（198.18.0.1/30 绑架、v0.67
// bind 失败），参数自定：172.19.0.1/30 与 FakeIP
// 池不重叠、gVisor、MTU 1400、endpoint-independent
// -nat false、dns-hijack any:53+tcp。YAML 里 tun
// enable:false，ApplyConfig 不再 ReCreateTun。
var tunMu sync.Mutex
var tunListener *sing_tun.Listener
var tunFd int

func startTunDirect(fd int, ipv6 bool) error {
	tunMu.Lock()
	defer tunMu.Unlock()
	if tunListener != nil {
		_ = tunListener.Close()
		tunListener = nil
		tunFd = 0
	}
	opts := LC.Tun{
		Enable:              true,
		Stack:               constant.TunGvisor,
		DNSMode:             "hijack",
		DNSHijack:           []string{"any:53", "tcp://any:53"},
		AutoRoute:           false,
		AutoDetectInterface: false,
		MTU:                 1400,
		Inet4Address: []netip.Prefix{
			netip.MustParsePrefix("172.19.0.1/30")},
		EndpointIndependentNat: false,
		UDPTimeout:             300,
		FileDescriptor:         fd,
	}
	if ipv6 {
		opts.Inet6Address = []netip.Prefix{
			netip.MustParsePrefix("fdfe:dcba:9876::1/126")}
	}
	l, err := sing_tun.New(opts, tunnel.Tunnel)
	if err != nil {
		return err
	}
	tunListener = l
	tunFd = fd
	logrus.Infof("prowl mihomo tun direct ok fd=%d "+
		"addr=172.19.0.1/30 stack=gVisor mtu=1400 "+
		"ein=false ipv6=%v", fd, ipv6)
	return nil
}

func stopTunDirect() {
	tunMu.Lock()
	defer tunMu.Unlock()
	if tunListener != nil {
		_ = tunListener.Close()
		tunListener = nil
		tunFd = 0
	}
}

//export prowl_mihomo_tun_fd
func prowl_mihomo_tun_fd() C.int32_t {
	tunMu.Lock()
	defer tunMu.Unlock()
	if tunListener == nil {
		return 0
	}
	return C.int32_t(tunFd)
}

func cstr(s string) *C.char {
	if s == "" {
		return nil
	}
	return C.CString(s)
}

//export prowl_mihomo_version
func prowl_mihomo_version() *C.char {
	return C.CString(constant.Version)
}

//export prowl_mihomo_free
func prowl_mihomo_free(p *C.char) {
	C.free(unsafe.Pointer(p))
}

//export prowl_mihomo_check
func prowl_mihomo_check(homeDir, yamlText *C.char) *C.char {
	constant.SetHomeDir(C.GoString(homeDir))
	_, err := executor.ParseWithBytes(
		[]byte(C.GoString(yamlText)))
	if err != nil {
		return cstr(err.Error())
	}
	return nil
}

//export prowl_mihomo_start
func prowl_mihomo_start(homeDir, yamlText *C.char,
	fd C.int32_t, ipv6 C.int32_t) *C.char {
	home := C.GoString(homeDir)
	constant.SetHomeDir(home)
	// 内核日志落文件：Android stderr 无处可看，启动失败
	// 必须留痕（Jamie 真机切 mihomo 超时无日志教训）。
	if f, err := os.OpenFile(filepath.Join(home, "mihomo.log"),
		os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600); err == nil {
		logrus.SetOutput(f)
		logrus.SetLevel(logrus.InfoLevel)
	}
	logrus.Infof("prowl mihomo bridge start")
	cfg, err := executor.ParseWithBytes(
		[]byte(C.GoString(yamlText)))
	if err != nil {
		return cstr(err.Error())
	}
	hub.ApplyConfig(cfg)
	if fd > 0 {
		if err := startTunDirect(int(fd), ipv6 != 0); err != nil {
			logrus.Errorf("prowl mihomo tun direct fail: %v", err)
			return cstr("tun direct: " + err.Error())
		}
	}
	return nil
}

//export prowl_mihomo_stop
func prowl_mihomo_stop() {
	protectGen.Add(1)
	stopTunDirect()
	executor.Shutdown()
}
