"use client";

import { useEffect, useRef, useState } from "react";

/**
 * Dependency-free SVG bar chart. Bars are drawn from the values passed in —
 * no chart library, no invented data. `valueLabel` formats the axis labels.
 *
 * Responsive behaviour: the chart measures its own container with a
 * ResizeObserver and draws in real pixels, so it fills any width from
 * 320px phones to wide desktops without shrinking its text — the SVG
 * never scales below its drawn size. With many bars on a narrow screen
 * the bars get thinner, value labels are dropped, and every nth x-axis
 * label is shown so labels never overlap or clip.
 */
export default function BarChart({
  data,
  height = 180,
  valueLabel = (v: number) => String(v),
  title,
}: {
  data: { label: string; value: number }[];
  height?: number;
  valueLabel?: (v: number) => string;
  title?: string;
}) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(560);

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;
    const update = () => setWidth(Math.max(240, Math.floor(el.clientWidth)));
    update();
    const ro = new ResizeObserver(update);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  if (data.length === 0) {
    return <p className="text-sm text-slate-400">No data to chart yet.</p>;
  }
  const max = Math.max(...data.map((d) => d.value), 1);
  const barGap = 8;
  const barWidth = Math.max(4, (width - barGap * (data.length + 1)) / data.length);
  const chartHeight = height - 36;
  // Value labels need room above a bar; x labels need ~56px each.
  const showValues = barWidth >= 28;
  const labelStep = Math.max(1, Math.ceil(data.length / Math.max(1, Math.floor(width / 56))));
  return (
    <div ref={containerRef} className="w-full min-w-0">
      <figure>
        {title ? (
          <figcaption className="mb-2 text-sm font-medium text-slate-200">{title}</figcaption>
        ) : null}
        <svg
          viewBox={`0 0 ${width} ${height}`}
          className="block h-auto w-full"
          role="img"
          aria-label={
            title ?? `Bar chart: ${data.map((d) => `${d.label} ${valueLabel(d.value)}`).join(", ")}`
          }
        >
          {data.map((d, i) => {
            const barHeight = (d.value / max) * chartHeight;
            const x = barGap + i * (barWidth + barGap);
            const y = chartHeight - barHeight;
            return (
              <g key={d.label}>
                <rect
                  x={x}
                  y={y}
                  width={barWidth}
                  height={Math.max(barHeight, 2)}
                  rx={3}
                  // Alternating pink / purple bars, as in the Creative
                  // Edition "Throughput — events per minute" chart.
                  fill={i % 2 === 0 ? "#f472b6" : "#c084fc"}
                />
                {showValues ? (
                  <text
                    x={x + barWidth / 2}
                    y={y - 4}
                    textAnchor="middle"
                    fontSize="12"
                    fill="#e2e8f0"
                  >
                    {valueLabel(d.value)}
                  </text>
                ) : null}
                {i % labelStep === 0 ? (
                  <text
                    x={x + barWidth / 2}
                    y={height - 8}
                    textAnchor="middle"
                    fontSize="12"
                    fill="#94a3b8"
                  >
                    {d.label}
                  </text>
                ) : null}
              </g>
            );
          })}
        </svg>
      </figure>
    </div>
  );
}
