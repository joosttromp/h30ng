#!/system/bin/sh
# After Android has started: the Qualcomm touch daemon has no hardware on the H30 and restarts forever, filling the kernel log.
i=0; while [ $i -lt 12 ]; do
  case "$(getprop init.svc.vendor.hbtp)" in running|restarting) stop vendor.hbtp; echo "h30ng_late: vendor.hbtp stopped" > /dev/kmsg ;; esac
  sleep 10; i=$((i + 1))
done
